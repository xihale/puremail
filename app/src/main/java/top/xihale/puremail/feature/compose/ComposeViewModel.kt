package top.xihale.puremail.feature.compose

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.EmailTemplate
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.DeviceContactsRepository
import top.xihale.puremail.data.LocalFallbackDraft
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.NoOpDeviceContactsRepository
import top.xihale.puremail.data.SerializableAddress
import top.xihale.puremail.data.SerializableAttachment
import top.xihale.puremail.data.SerializableComposeBlock
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.buildDraftPayload
import top.xihale.puremail.data.pruneOrphanedInlineAttachments
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.thread.ReplyToMismatchLevel
import top.xihale.puremail.feature.thread.analyzeReplyToMismatch
import top.xihale.puremail.navigation.RouteLaunchState
import top.xihale.puremail.util.HtmlPlainText
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.isValidEmailAddress
import top.xihale.puremail.util.runSuspendCatching
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal const val MAX_COMPOSE_ATTACHMENT_BYTES = 26_214_400L // Matches core mail_model::MAX_ATTACHMENTS_BYTES (25 MiB)
internal const val MAX_COMPRESSIBLE_IMAGE_STAGING_BYTES = 100L * 1024L * 1024L
internal const val MAX_RECIPIENT_SUGGESTIONS = 8
internal const val SUGGESTION_DEBOUNCE_MS = 150L

enum class RecipientSuggestionSource {
    RECENT,
    CONTACTS,
}

@Immutable
data class RecipientSuggestion(
    val address: Address,
    val source: RecipientSuggestionSource,
)

/**
 * Merges recent email correspondents with Android device contacts:
 * - Preserves recent correspondent ranking ahead of never-emailed phonebook contacts.
 * - Deduplicates by case-insensitive trimmed email address.
 * - Enriches blank/missing correspondent display names from matching device contacts.
 * - Caps the merged list at [limit] rows to avoid overflowing above the soft keyboard.
 */
internal fun mergeRecipientSuggestions(
    recent: List<Address>,
    deviceContacts: List<Address>,
    limit: Int = MAX_RECIPIENT_SUGGESTIONS,
): List<RecipientSuggestion> {
    if (limit <= 0) return emptyList()

    val contactNameByEmail = HashMap<String, String>(deviceContacts.size)
    for (contact in deviceContacts) {
        val emailKey = contact.email.trim().lowercase()
        val displayName = contact.name?.trim()?.takeIf { it.isNotEmpty() }
        if (emailKey.isNotEmpty() && displayName != null) {
            contactNameByEmail.putIfAbsent(emailKey, displayName)
        }
    }

    val merged = ArrayList<RecipientSuggestion>(limit)
    val seenEmails = HashSet<String>(limit)

    for (correspondent in recent) {
        if (merged.size >= limit) break
        val trimmedEmail = correspondent.email.trim()
        val emailKey = trimmedEmail.lowercase()
        if (emailKey.isEmpty() || !seenEmails.add(emailKey)) continue

        val existingName = correspondent.name?.trim()?.takeIf { it.isNotEmpty() }
        val enrichedName = existingName ?: contactNameByEmail[emailKey]
        merged.add(
            RecipientSuggestion(
                address = Address(name = enrichedName, email = trimmedEmail),
                source = RecipientSuggestionSource.RECENT,
            ),
        )
    }

    for (contact in deviceContacts) {
        if (merged.size >= limit) break
        val trimmedEmail = contact.email.trim()
        val emailKey = trimmedEmail.lowercase()
        if (emailKey.isEmpty() || !seenEmails.add(emailKey)) continue

        val displayName = contact.name?.trim()?.takeIf { it.isNotEmpty() }
        merged.add(
            RecipientSuggestion(
                address = Address(name = displayName, email = trimmedEmail),
                source = RecipientSuggestionSource.CONTACTS,
            ),
        )
    }

    return merged
}

enum class ComposeMode {
    NEW,
    REPLY,
    REPLY_ALL,
    FORWARD,
    FORWARD_AS_ATTACHMENT,
    EDIT_DRAFT,
}

enum class RecipientField {
    TO,
    CC,
    BCC,
}

enum class DraftSaveStatus {
    IDLE,
    SAVING,
    SAVED,
    SAVED_LOCALLY,
}

enum class ComposeCloseBlockReason {
    INVALID_PENDING_RECIPIENT,
    PERSISTENCE_FAILED,
    STAGING_ATTACHMENTS_IN_PROGRESS,
}

@Immutable
data class StagingAttachment(
    val id: String,
    val filename: String,
    val mimeType: String,
    val bytesCopied: Long = 0L,
    val totalBytes: Long? = null,
) {
    val progress: Float?
        get() =
            totalBytes
                ?.takeIf { it > 0L }
                ?.let { total -> (bytesCopied.toFloat() / total.toFloat()).coerceIn(0f, 1f) }
}

data class PickedAttachmentMetadata(
    val filename: String,
    val mimeType: String,
    val declaredSizeBytes: Long?,
)

internal interface PickedAttachmentSource {
    fun queryMetadata(): PickedAttachmentMetadata

    fun openInputStream(): InputStream?
}

interface ComposeAttachmentUriReader {
    fun queryMetadata(uri: Uri): PickedAttachmentMetadata

    fun openInputStream(uri: Uri): InputStream?
}

object NoOpComposeAttachmentUriReader : ComposeAttachmentUriReader {
    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata =
        PickedAttachmentMetadata(
            filename = "attachment",
            mimeType = "application/octet-stream",
            declaredSizeBytes = null,
        )

    override fun openInputStream(uri: Uri): InputStream? = null
}

class AndroidComposeAttachmentUriReader(
    context: Context,
) : ComposeAttachmentUriReader {
    private val appContext = context.applicationContext

    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata {
        val resolver = appContext.contentResolver
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        var rawFilename: String? = null
        var declaredSize: Long? = null
        runCatching {
            val cursor =
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        rawFilename = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        val size = cursor.getLong(sizeIdx)
                        if (size >= 0L) {
                            declaredSize = size
                        }
                    }
                }
            } finally {
                cursor?.close()
            }
        }
        return PickedAttachmentMetadata(
            filename = sanitizeAttachmentFilename(rawFilename),
            mimeType = mimeType,
            declaredSizeBytes = declaredSize,
        )
    }

    override fun openInputStream(uri: Uri): InputStream? = appContext.contentResolver.openInputStream(uri)
}

sealed interface ComposeCloseResult {
    data object ReadyToClose : ComposeCloseResult

    data class Blocked(
        val reason: ComposeCloseBlockReason,
        val invalidRecipients: List<String> = emptyList(),
    ) : ComposeCloseResult
}

@Immutable
sealed interface ComposeUndoAction {
    val id: Long

    @Immutable
    data class RemovedRecipient(
        override val id: Long,
        val field: RecipientField,
        val address: Address,
        val index: Int,
    ) : ComposeUndoAction

    @Immutable
    data class RemovedAttachment(
        override val id: Long,
        val attachment: OutgoingAttachment,
        val sizeBytes: Long?,
        val index: Int,
    ) : ComposeUndoAction
}

data class ComposeInitialParams(
    val mode: ComposeMode = ComposeMode.NEW,
    val accountId: String? = null,
    val replyToEmailId: String? = null,
    val draftEmailId: String? = null,
    val localDraftId: String? = null,
    val threadId: String? = null,
    val mailboxId: String? = null,
    val prefillTo: List<String> = emptyList(),
    val prefillCc: List<String> = emptyList(),
    val prefillBcc: List<String> = emptyList(),
    val prefillSubject: String = "",
    val prefillBody: String = "",
    val mailtoUri: String? = null,
    val sharedAttachments: List<OutgoingAttachment> = emptyList(),
    val oversizedFilenames: List<String> = emptyList(),
    val unreadableFilenames: List<String> = emptyList(),
    val prefillQuotedText: String? = null,
    val prefillFromEmail: String? = null,
    val prefillFromName: String? = null,
    val prefillReplyToEmail: String? = null,
    val prefillBodyHtml: String? = null,
    val prefillSignature: String? = null,
    val prefillSignaturePlacement: SignaturePlacement? = null,
    val prefillIncludeSentFromFooter: Boolean? = null,
    val outboxOpId: String? = null,
    val prefillFollowUpAtMillis: Long? = null,
    val prefillBlocks: List<ComposeBlock> = emptyList(),
    val restoreExactPrefill: Boolean = false,
)

sealed interface ComposeStatus {
    data object Loading : ComposeStatus

    data object Editing : ComposeStatus

    data object Sending : ComposeStatus

    data object Queued : ComposeStatus

    data object SavingDraft : ComposeStatus

    data object Sent : ComposeStatus

    data object DraftSaved : ComposeStatus

    data object Discarded : ComposeStatus
}

@Immutable
data class PendingTemplateInsertion(
    val template: EmailTemplate,
    val resolvedSubject: String?,
    val resolvedBody: String,
)

@Immutable
sealed interface PendingPlaceholderDispatch {
    val placeholders: List<String>

    @Immutable
    data class Send(
        override val placeholders: List<String>,
    ) : PendingPlaceholderDispatch

    @Immutable
    data class Schedule(
        override val placeholders: List<String>,
        val scheduledAtMillis: Long? = null,
    ) : PendingPlaceholderDispatch
}

@Immutable
enum class PendingForgottenAttachmentAction {
    SEND,
    SCHEDULE_SEND,
}

@Immutable
data class ComposeImageSizeOption(
    val preset: ComposeImageSizePreset,
    val totalAttachmentBytes: Long,
    val isOverLimit: Boolean,
    val isEstimated: Boolean = false,
)

@Immutable
data class ComposeImageSizeSheetState(
    val photoCount: Int,
    val selectedPreset: ComposeImageSizePreset,
    val recommendedPreset: ComposeImageSizePreset?,
    val options: List<ComposeImageSizeOption>,
    val isOverLimitRecovery: Boolean,
    val isComputing: Boolean = false,
)

@Immutable
data class ReplyToRedirectNotice(
    val replyToAddresses: List<Address>,
    val originalFromAddresses: List<Address>,
    val mismatchLevel: ReplyToMismatchLevel = ReplyToMismatchLevel.CROSS_DOMAIN,
    val primaryMismatchedAddress: Address? = replyToAddresses.firstOrNull(),
    val additionalMismatchCount: Int = 0,
)

@Immutable
data class ComposeUiState(
    val mode: ComposeMode = ComposeMode.NEW,
    val accounts: List<Account> = emptyList(),
    val selectedAccountId: String? = null,
    val availableFromIdentities: List<Address> = emptyList(),
    val selectedFrom: Address? = null,
    val replyTo: Address? = null,
    val replyToRedirectNotice: ReplyToRedirectNotice? = null,
    val to: List<Address> = emptyList(),
    val cc: List<Address> = emptyList(),
    val bcc: List<Address> = emptyList(),
    val toInput: String = "",
    val ccInput: String = "",
    val bccInput: String = "",
    val activeRecipientField: RecipientField = RecipientField.TO,
    val showCcBcc: Boolean = false,
    val suggestions: List<RecipientSuggestion> = emptyList(),
    val hasContactsPermission: Boolean = false,
    val isRecipientFieldFocused: Boolean = false,
    val contactsPermissionBannerDismissed: Boolean = false,
    val contactsPermissionRequested: Boolean = false,
    val deviceContactsSuggestionsEnabled: Boolean = true,
    val subject: String = "",
    val body: String = "",
    val bodyValue: TextFieldValue = TextFieldValue(""),
    val blocks: List<ComposeBlock> = listOf(ComposeBlock.Text(id = INITIAL_TEXT_BLOCK_ID)),
    val activeTextBlockId: String = INITIAL_TEXT_BLOCK_ID,
    val signature: String = "",
    val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    val includeSentFromFooter: Boolean = false,
    val quotedText: String? = null,
    val attachments: List<OutgoingAttachment> = emptyList(),
    val attachmentSizes: Map<String, Long> = emptyMap(),
    val stagingAttachments: List<StagingAttachment> = emptyList(),
    val imageSizePreset: ComposeImageSizePreset = ComposeImageSizePreset.ACTUAL,
    val imageSizeSheetState: ComposeImageSizeSheetState? = null,
    val isApplyingImageSizePreset: Boolean = false,
    val missingAttachmentNames: List<String> = emptyList(),
    val forwardSourceLoadFailed: Boolean = false,
    val isRetryingAttachments: Boolean = false,
    val inReplyToEmailId: String? = null,
    val draftEmailId: String? = null,
    val localDraftId: String? = null,
    val outboxOpId: String? = null,
    val followUpAtMillis: Long? = null,
    val draftSaveStatus: DraftSaveStatus = DraftSaveStatus.IDLE,
    val canUndoBody: Boolean = false,
    val pendingUndo: ComposeUndoAction? = null,
    val status: ComposeStatus = ComposeStatus.Editing,
    val error: String? = null,
    @StringRes val errorResId: Int? = null,
    val errorArg: String? = null,
    val hasUnsavedChanges: Boolean = false,
    val templates: List<EmailTemplate> = emptyList(),
    val templateSearchQuery: String = "",
    val showTemplatePicker: Boolean = false,
    val pendingPlaceholderTemplate: EmailTemplate? = null,
    val pendingPlaceholderDispatch: PendingPlaceholderDispatch? = null,
    val pendingForgottenAttachmentAction: PendingForgottenAttachmentAction? = null,
    val pendingSendConfirmation: Boolean = false,
    val pendingScheduleSheetOpen: Boolean = false,
    val pendingSubjectReplaceConfirmation: PendingTemplateInsertion? = null,
    val showSaveTemplateDialog: Boolean = false,
    @StringRes val templateFeedbackResId: Int? = null,
) {
    val isLoading: Boolean get() = status is ComposeStatus.Loading
    val isSending: Boolean get() = status is ComposeStatus.Sending
    val isSavingDraft: Boolean get() = status is ComposeStatus.SavingDraft || draftSaveStatus == DraftSaveStatus.SAVING
    val isSubmitting: Boolean get() = status is ComposeStatus.Sending || status is ComposeStatus.SavingDraft
    val draftSaved: Boolean get() = status is ComposeStatus.DraftSaved || draftSaveStatus == DraftSaveStatus.SAVED
    val totalAttachmentBytes: Long
        get() = attachments.sumOf { attachmentSizes[it.path] ?: 0L }
    val regularAttachments: List<OutgoingAttachment>
        get() = attachments.filterNot { it.isInline }
    val inlineAttachments: List<OutgoingAttachment>
        get() = attachments.filter { it.isInline }
    val compressibleImageAttachmentCount: Int
        get() =
            regularAttachments.count {
                ComposeImageCompressor.isCompressibleImageAttachment(it.filename, it.mimeType)
            }
    val hasCompressibleImageAttachments: Boolean
        get() = compressibleImageAttachmentCount > 0
    val hasInlineImages: Boolean
        get() = blocks.any { it is ComposeBlock.InlineImage }
    val hasPendingInlineImages: Boolean
        get() = blocks.any { it is ComposeBlock.PendingInlineImage }
    val activeTextBlock: ComposeBlock.Text
        get() =
            blocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == activeTextBlockId }
                ?: blocks.filterIsInstance<ComposeBlock.Text>().firstOrNull()
                ?: ComposeBlock.Text(id = INITIAL_TEXT_BLOCK_ID, value = bodyValue)
    val activeTextValue: TextFieldValue
        get() = activeTextBlock.value
    val isStagingAttachments: Boolean
        get() = stagingAttachments.isNotEmpty() || hasPendingInlineImages
    val isEvaluatingOverLimitRecovery: Boolean
        get() = imageSizeSheetState?.isOverLimitRecovery == true
    val isProcessingAttachments: Boolean
        get() = isStagingAttachments || isApplyingImageSizePreset || isEvaluatingOverLimitRecovery
    val isAttachmentsOverLimit: Boolean
        get() = totalAttachmentBytes > MAX_COMPOSE_ATTACHMENT_BYTES
    val isAutosaveBlockedByMissingAttachments: Boolean
        get() = missingAttachmentNames.isNotEmpty()
    val canRetryDraftAttachments: Boolean
        get() = mode == ComposeMode.EDIT_DRAFT && draftEmailId != null && isAutosaveBlockedByMissingAttachments
    val canRetryForwardSource: Boolean
        get() = mode == ComposeMode.FORWARD_AS_ATTACHMENT && forwardSourceLoadFailed

    val showContactsPermissionBanner: Boolean
        get() =
            !hasContactsPermission &&
                deviceContactsSuggestionsEnabled &&
                !contactsPermissionBannerDismissed &&
                (isRecipientFieldFocused || toInput.isNotBlank() || ccInput.isNotBlank() || bccInput.isNotBlank())

    val hasContentOrDraft: Boolean
        get() =
            draftEmailId != null ||
                localDraftId != null ||
                hasUnsavedChanges ||
                to.isNotEmpty() ||
                cc.isNotEmpty() ||
                bcc.isNotEmpty() ||
                toInput.isNotBlank() ||
                ccInput.isNotBlank() ||
                bccInput.isNotBlank() ||
                subject.isNotBlank() ||
                body.isNotBlank() ||
                hasInlineImages ||
                attachments.isNotEmpty() ||
                isStagingAttachments

    /**
     * Returns true whenever there are edits that have not yet been autosaved (to server or local fallback),
     * or an uncommitted recipient input remains.
     */
    val shouldConfirmDiscard: Boolean
        get() =
            (hasUnsavedChanges && draftSaveStatus != DraftSaveStatus.SAVED && draftSaveStatus != DraftSaveStatus.SAVED_LOCALLY) ||
                (attachments.isNotEmpty() && (outboxOpId == null || hasUnsavedChanges)) ||
                toInput.isNotBlank() ||
                ccInput.isNotBlank() ||
                bccInput.isNotBlank()
}

data class ComposeQuoteStrings(
    val unknownSender: String = "Unknown sender",
    val formatAttributionWithDate: (date: String, sender: String) -> String = { date, sender ->
        "On $date, $sender wrote:"
    },
    val formatAttributionEarlier: (sender: String) -> String = { sender ->
        "On earlier message, $sender wrote:"
    },
) {
    companion object {
        fun fromResources(resources: Resources): ComposeQuoteStrings =
            ComposeQuoteStrings(
                unknownSender = resources.getString(R.string.compose_quote_unknown_sender),
                formatAttributionWithDate = { date, sender ->
                    resources.getString(R.string.compose_quote_attribution_with_date, date, sender)
                },
                formatAttributionEarlier = { sender ->
                    resources.getString(R.string.compose_quote_attribution_earlier, sender)
                },
            )
    }
}

class ComposeViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val initialParams: ComposeInitialParams = ComposeInitialParams(),
    private val savedStateHandle: SavedStateHandle,
    private val operationScope: CoroutineScope = mailRepository.applicationScope,
    private val onUndoSend: (ComposeInitialParams) -> Unit = { params ->
        RouteLaunchState.pendingUndoSendReopen.value = params
    },
    private val attachmentCacheDir: File? = null,
    private val autosaveDebounceMs: Long = DEFAULT_AUTOSAVE_DEBOUNCE_MS,
    private val deviceContactsRepository: DeviceContactsRepository = NoOpDeviceContactsRepository,
    private val is24HourSystem: Boolean = true,
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
    private val attachmentUriReader: ComposeAttachmentUriReader = NoOpComposeAttachmentUriReader,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val quoteStrings: ComposeQuoteStrings = ComposeQuoteStrings(),
) : ViewModel() {
    private val _uiState =
        MutableStateFlow(
            ComposeUiState(
                mode = initialParams.mode,
                draftEmailId = initialParams.draftEmailId,
                localDraftId = initialParams.localDraftId,
                outboxOpId = initialParams.outboxOpId,
                followUpAtMillis = initialParams.prefillFollowUpAtMillis,
                attachments = initialParams.sharedAttachments,
                attachmentSizes = emptyMap(),
                hasContactsPermission = deviceContactsRepository.hasReadContactsPermission(),
                contactsPermissionBannerDismissed = settingsRepository.settings.value.contactsPermissionBannerDismissed,
                contactsPermissionRequested = settingsRepository.settings.value.contactsPermissionRequested,
                deviceContactsSuggestionsEnabled = settingsRepository.settings.value.deviceContactsSuggestionsEnabled,
            ),
        )
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()
    private val _stagingProgressBytes = MutableStateFlow<Map<String, Long>>(emptyMap())
    val stagingProgressBytes: StateFlow<Map<String, Long>> = _stagingProgressBytes.asStateFlow()
    val accountAvatars: StateFlow<Map<String, String>> = mailRepository.accountAvatars
    val localFallbackDrafts: StateFlow<List<LocalFallbackDraft>> = mailRepository.localFallbackDrafts

    private data class BodyHistorySnapshot(
        val blocks: List<ComposeBlock>,
        val activeTextBlockId: String,
        val inlineAttachments: List<OutgoingAttachment>,
    )

    private val bodyHistory = ArrayDeque<BodyHistorySnapshot>()
    private val focusedRecipientFields = mutableSetOf<RecipientField>()
    private var suggestionJob: Job? = null
    private var autosaveJob: Job? = null
    private val saveMutex = Mutex()
    private var isAutosaveInFlight = false
    private var pendingResave = false
    private var lastSavedFingerprint: String? = null
    private var isInitialized = false
    private val sessionId: String = UUID.randomUUID().toString()
    private val sessionStagedPaths = ConcurrentHashMap.newKeySet<String>()
    private val resizedVariantPaths = ConcurrentHashMap.newKeySet<String>()
    private val outboxStagedAttachmentPaths = ConcurrentHashMap.newKeySet<String>()
    private val stagingTasks = ConcurrentHashMap<String, ActiveStagingTask>()
    private val inlinePhotoStagingTasks = ConcurrentHashMap<String, ActiveStagingTask>()
    private val stagingSemaphore = Semaphore(MAX_CONCURRENT_STAGING_TASKS)
    private val imageCompressionSemaphore = Semaphore(MAX_CONCURRENT_IMAGE_COMPRESSION_TASKS)
    private var outboxCommitHandedOffToUndo = false
    private var nextUndoId: Long = 0L
    private var bypassPlaceholderGuardOnceForScheduleFingerprint: String? = null
    private var bypassPlaceholderGuardOnceForSendFingerprint: String? = null
    private val compressibleImageRecords = ConcurrentHashMap<String, CompressibleImageRecord>()
    private val variantPathToOriginalPath = ConcurrentHashMap<String, String>()
    private val pendingOverLimitImages = ConcurrentHashMap<String, PendingOverLimitImage>()
    private var imageSizeComputationJob: Job? = null
    private var imageSizeApplyJob: Job? = null

    private data class VariantFile(
        val attachment: OutgoingAttachment,
        val sizeBytes: Long,
    )

    private class CompressibleImageRecord(
        val originalAttachment: OutgoingAttachment,
        @Volatile var originalSizeBytes: Long,
    ) {
        @Volatile var cachedWidth: Int? = null

        @Volatile var cachedHeight: Int? = null

        val variants: ConcurrentHashMap<ComposeImageSizePreset, VariantFile> =
            ConcurrentHashMap<ComposeImageSizePreset, VariantFile>().apply {
                put(
                    ComposeImageSizePreset.ACTUAL,
                    VariantFile(originalAttachment, originalSizeBytes),
                )
            }
    }

    private data class PendingOverLimitImage(
        val attachment: OutgoingAttachment,
        val sizeBytes: Long,
    )

    private class ActiveStagingTask(
        val job: Job,
        val destPath: AtomicReference<String?> = AtomicReference(null),
    )

    private class AttachmentTooLargeException : Exception()

    private var forwardSourceSubject: String? = null

    init {
        if (initialParams.outboxOpId != null) {
            outboxStagedAttachmentPaths += initialParams.sharedAttachments.map { it.path }
        }
        observeDraftSavedEvents()
        observeContactsSettings()
        observeTemplates()
        initialize()
    }

    override fun onCleared() {
        suggestionJob?.cancel()
        imageSizeComputationJob?.cancel()
        imageSizeApplyJob?.cancel()
        val stagingPathsToDelete = cancelAndCollectActiveStagingPaths()
        val state = _uiState.value
        val unusedImagePaths = collectUnusedImageSizePaths(state.attachments)
        val allImmediateCleanupPaths = stagingPathsToDelete + unusedImagePaths
        if (allImmediateCleanupPaths.isNotEmpty()) {
            operationScope.launch(ioDispatcher) {
                deletePartialStagingFiles(allImmediateCleanupPaths)
            }
        }
        val pendingOutboxOpId = state.outboxOpId
        if (pendingOutboxOpId != null && !outboxCommitHandedOffToUndo) {
            _uiState.update { it.copy(outboxOpId = null) }
            releaseOutboxEditAsync(pendingOutboxOpId, state.attachments)
        } else {
            ComposeAttachmentStaging.clearActivePaths(sessionId)
            if (!outboxCommitHandedOffToUndo) {
                val outboxPathsSnapshot = snapshotAndClearOutboxStagedPaths()
                if (outboxPathsSnapshot.isNotEmpty()) {
                    operationScope.launch(ioDispatcher) {
                        deleteOutboxStagedFiles(outboxPathsSnapshot)
                    }
                }
            }
        }
    }

    private fun observeContactsSettings() {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { state ->
                    state.copy(
                        deviceContactsSuggestionsEnabled = settings.deviceContactsSuggestionsEnabled,
                        contactsPermissionBannerDismissed = settings.contactsPermissionBannerDismissed,
                        contactsPermissionRequested = settings.contactsPermissionRequested,
                    )
                }
            }
        }
    }

    private fun observeTemplates() {
        viewModelScope.launch {
            mailRepository.templates.collect { allTemplates ->
                val accountId = _uiState.value.selectedAccountId
                val scoped = filterTemplatesForAccount(allTemplates, accountId)
                _uiState.update { it.copy(templates = scoped) }
            }
        }
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshTemplates() }
        }
    }

    private fun filterTemplatesForAccount(
        allTemplates: List<EmailTemplate>,
        accountId: String?,
    ): List<EmailTemplate> =
        allTemplates.filter { template ->
            template.accountId == null || accountId == null || template.accountId == accountId
        }

    private fun observeDraftSavedEvents() {
        viewModelScope.launch {
            mailRepository.draftSavedEvents.collect { event ->
                val current = _uiState.value
                val matchesOwnForegroundSave = event.requestToken != null && event.requestToken == sessionId
                val matchesExistingDraft =
                    !event.isBackground &&
                        event.requestToken == null &&
                        current.draftEmailId != null &&
                        current.draftEmailId == event.emailId
                if (current.selectedAccountId == event.accountId &&
                    current.status !is ComposeStatus.Sent &&
                    current.status !is ComposeStatus.Discarded &&
                    (matchesOwnForegroundSave || matchesExistingDraft)
                ) {
                    if (current.draftEmailId != event.emailId) {
                        _uiState.update { it.copy(draftEmailId = event.emailId) }
                        savedStateHandle[KEY_DRAFT_EMAIL_ID] = event.emailId
                    }
                }
            }
        }
    }

    private fun initialize() {
        viewModelScope.launch {
            _uiState.update { it.copy(status = ComposeStatus.Loading) }

            if (mailRepository.accounts.value.isEmpty()) {
                runSuspendCatching { mailRepository.refreshAccountsAndMailboxes() }
            }
            val accounts = mailRepository.accounts.value
            val settings = settingsRepository.settings.value

            val hasRestoredState = savedStateHandle.get<Boolean>(KEY_HAS_SAVED_STATE) == true
            if (hasRestoredState) {
                val restoredAccountId = savedStateHandle.get<String>(KEY_ACCOUNT_ID)
                val chosenAccount =
                    accounts.firstOrNull { it.id == restoredAccountId }
                        ?: accounts.firstOrNull { it.id == initialParams.accountId }
                        ?: accounts.firstOrNull { it.id == settings.defaultAccountId }
                        ?: accounts.firstOrNull()
                val accountId = chosenAccount?.id
                val fromIdentities = buildFromIdentities(chosenAccount, settings)
                val restoredFrom = savedStateHandle.get<String>(KEY_FROM)?.let(::parseAddress)
                val matchedFrom =
                    restoredFrom?.let { target ->
                        fromIdentities.firstOrNull { it.email.equals(target.email, ignoreCase = true) } ?: target
                    } ?: fromIdentities.firstOrNull()
                val allIdentities =
                    if (matchedFrom != null && fromIdentities.none { it.email.equals(matchedFrom.email, ignoreCase = true) }) {
                        listOf(matchedFrom) + fromIdentities
                    } else {
                        fromIdentities
                    }
                val toList = savedStateHandle.get<ArrayList<String>>(KEY_TO).orEmpty().mapNotNull(::parseAddress)
                val ccList = savedStateHandle.get<ArrayList<String>>(KEY_CC).orEmpty().mapNotNull(::parseAddress)
                val bccList = savedStateHandle.get<ArrayList<String>>(KEY_BCC).orEmpty().mapNotNull(::parseAddress)
                val toInput = savedStateHandle.get<String>(KEY_TO_INPUT).orEmpty()
                val ccInput = savedStateHandle.get<String>(KEY_CC_INPUT).orEmpty()
                val bccInput = savedStateHandle.get<String>(KEY_BCC_INPUT).orEmpty()
                val subject = savedStateHandle.get<String>(KEY_SUBJECT).orEmpty()
                val body = savedStateHandle.get<String>(KEY_BODY).orEmpty()
                val draftEmailId = savedStateHandle.get<String>(KEY_DRAFT_EMAIL_ID) ?: initialParams.draftEmailId
                val localDraftId =
                    if (savedStateHandle.contains(KEY_LOCAL_DRAFT_ID)) {
                        savedStateHandle.get<String>(KEY_LOCAL_DRAFT_ID)
                    } else {
                        initialParams.localDraftId
                    }
                val outboxOpId =
                    if (savedStateHandle.contains(KEY_OUTBOX_OP_ID)) {
                        savedStateHandle.get<String>(KEY_OUTBOX_OP_ID)
                    } else {
                        initialParams.outboxOpId
                    }
                val followUpAtMillis =
                    if (savedStateHandle.contains(KEY_FOLLOW_UP_AT_MILLIS)) {
                        savedStateHandle.get<Long>(KEY_FOLLOW_UP_AT_MILLIS)
                    } else {
                        initialParams.prefillFollowUpAtMillis
                    }
                val inReplyToId = savedStateHandle.get<String>(KEY_IN_REPLY_TO_EMAIL_ID)
                val quotedText = savedStateHandle.get<String>(KEY_QUOTED_TEXT)
                val showCcBcc =
                    savedStateHandle.get<Boolean>(KEY_SHOW_CC_BCC)
                        ?: (ccList.isNotEmpty() || bccList.isNotEmpty() || ccInput.isNotBlank() || bccInput.isNotBlank())
                val hasUnsaved = savedStateHandle.get<Boolean>(KEY_HAS_UNSAVED_CHANGES) ?: false
                val isEditDraft = initialParams.mode == ComposeMode.EDIT_DRAFT
                val restoredIdentity = resolveIdentityProfile(chosenAccount, matchedFrom, settings)
                val restoredReplyTo =
                    if (savedStateHandle.contains(KEY_REPLY_TO)) {
                        savedStateHandle.get<String>(KEY_REPLY_TO)?.let(::parseAddress)
                    } else {
                        resolveReplyToAddress(restoredIdentity)
                    }
                val restoredPlacement =
                    savedStateHandle
                        .get<String>(KEY_SIGNATURE_PLACEMENT)
                        ?.let { runCatching { SignaturePlacement.valueOf(it) }.getOrNull() }
                        ?: restoredIdentity?.signaturePlacement
                        ?: SignaturePlacement.ABOVE_QUOTE
                val signature =
                    savedStateHandle.get<String>(KEY_SIGNATURE)
                        ?: if (isEditDraft || outboxOpId != null) {
                            ""
                        } else {
                            resolveSignatureForMode(
                                identity = restoredIdentity,
                                mode = initialParams.mode,
                                inReplyToEmailId = inReplyToId,
                                quotedText = quotedText,
                            )
                        }
                val includeFooter =
                    savedStateHandle.get<Boolean>(KEY_INCLUDE_SENT_FROM_FOOTER)
                        ?: if (isEditDraft || outboxOpId != null) {
                            false
                        } else {
                            settings.sentFromFooter
                        }
                val hasSavedAttachmentsKey = savedStateHandle.contains(KEY_ATTACHMENTS)
                val restoredAttachments =
                    if (hasSavedAttachmentsKey) {
                        decodePersistedAttachments(savedStateHandle.get<String>(KEY_ATTACHMENTS))
                    } else {
                        initialParams.sharedAttachments
                    }
                val priorMissingNames = savedStateHandle.get<ArrayList<String>>(KEY_MISSING_ATTACHMENTS).orEmpty()
                val recovery =
                    recoverRestoredAttachments(
                        restoredAttachments = restoredAttachments,
                        hasSavedAttachmentsKey = hasSavedAttachmentsKey,
                        draftEmailId = draftEmailId,
                        mode = initialParams.mode,
                        priorMissingNames = priorMissingNames,
                    )
                val restoredAttachmentSizes = resolveAttachmentSizesOnIo(recovery.attachments, recovery.knownSizes)
                val isBlockedByMissing = recovery.missingNames.isNotEmpty()
                val restoredTextBlock =
                    ComposeBlock.Text(
                        id = INITIAL_TEXT_BLOCK_ID,
                        value = TextFieldValue(text = body, selection = TextRange(body.length)),
                    )
                val decodedBlocks = decodePersistedBlocks(savedStateHandle.get<String>(KEY_BLOCKS))
                val restoredBlocks =
                    if (decodedBlocks.isNotEmpty()) {
                        val presentPaths = recovery.attachments.mapTo(HashSet()) { it.path }
                        val validBlocks =
                            decodedBlocks.filter { block ->
                                block !is ComposeBlock.InlineImage || block.path in presentPaths
                            }
                        normalizeComposeBlocks(validBlocks)
                    } else {
                        listOf(restoredTextBlock)
                    }
                val restoredActiveTextBlock = restoredBlocks.filterIsInstance<ComposeBlock.Text>().first()
                val restoredBody = blocksToBodyText(restoredBlocks)
                val restoredState =
                    _uiState.value.copy(
                        accounts = accounts,
                        selectedAccountId = accountId,
                        availableFromIdentities = allIdentities,
                        selectedFrom = matchedFrom,
                        replyTo = restoredReplyTo,
                        to = toList,
                        cc = ccList,
                        bcc = bccList,
                        toInput = toInput,
                        ccInput = ccInput,
                        bccInput = bccInput,
                        showCcBcc = showCcBcc,
                        subject = subject,
                        body = restoredBody,
                        bodyValue = restoredActiveTextBlock.value,
                        blocks = restoredBlocks,
                        activeTextBlockId = restoredActiveBlockId(restoredActiveTextBlock),
                        signature = signature,
                        signaturePlacement = restoredPlacement,
                        includeSentFromFooter = includeFooter,
                        quotedText = quotedText,
                        attachments = recovery.attachments,
                        attachmentSizes = restoredAttachmentSizes,
                        missingAttachmentNames = recovery.missingNames,
                        inReplyToEmailId = inReplyToId,
                        draftEmailId = draftEmailId,
                        localDraftId = localDraftId,
                        outboxOpId = outboxOpId,
                        followUpAtMillis = followUpAtMillis,
                        draftSaveStatus =
                            when {
                                isBlockedByMissing -> DraftSaveStatus.SAVED_LOCALLY
                                hasUnsaved -> DraftSaveStatus.IDLE
                                localDraftId != null -> DraftSaveStatus.SAVED_LOCALLY
                                draftEmailId != null -> DraftSaveStatus.SAVED
                                else -> DraftSaveStatus.IDLE
                            },
                        error = recovery.error?.message ?: _uiState.value.error,
                        errorResId = recovery.error?.resId ?: _uiState.value.errorResId,
                        errorArg = recovery.error?.arg ?: _uiState.value.errorArg,
                        hasUnsavedChanges = hasUnsaved,
                        status = ComposeStatus.Editing,
                    )
                _uiState.value = restoredState
                syncActiveStagedPaths(restoredState.attachments)
                persistState(restoredState)
                isInitialized = true
                val hasPendingRecipient = toInput.isNotBlank() || ccInput.isNotBlank() || bccInput.isNotBlank()
                if ((hasUnsaved || hasPendingRecipient) && !isBlockedByMissing) {
                    scheduleAutosave()
                }
                return@launch
            }

            // Determine initial account
            var chosenAccount =
                accounts.firstOrNull { it.id == initialParams.accountId }
                    ?: accounts.firstOrNull { it.id == settings.defaultAccountId }
                    ?: accounts.firstOrNull()

            // Restore directly from a durable local fallback draft if requested (or if editing a server draft
            // that has a newer unsynced local fallback copy), unless restoring an exact Undo Send snapshot.
            val fallbackDraft =
                if (!initialParams.restoreExactPrefill) {
                    initialParams.localDraftId?.let { targetLocalId ->
                        mailRepository.localFallbackDrafts.value.firstOrNull { it.id == targetLocalId }
                    } ?: if (initialParams.mode == ComposeMode.EDIT_DRAFT && initialParams.draftEmailId != null) {
                        mailRepository.localFallbackDrafts.value.firstOrNull { entry ->
                            entry.draftEmailId == initialParams.draftEmailId &&
                                (initialParams.accountId == null || entry.accountId == initialParams.accountId)
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }

            if (fallbackDraft != null) {
                val restoredState =
                    buildUiStateFromLocalFallback(
                        fallback = fallbackDraft,
                        accounts = accounts,
                        settings = settings,
                    )
                _uiState.value = restoredState
                lastSavedFingerprint = computeFingerprint(restoredState)
                persistState(restoredState)
                isInitialized = true
                return@launch
            }

            // Parse mailto: URI if provided
            val parsedMailto = initialParams.mailtoUri?.let(::parseMailtoUri)

            var toList =
                (initialParams.prefillTo + parsedMailto?.to.orEmpty())
                    .mapNotNull(::parseAddress)
                    .distinctBy { it.email.lowercase() }
            var ccList =
                (initialParams.prefillCc + parsedMailto?.cc.orEmpty())
                    .mapNotNull(::parseAddress)
                    .distinctBy { it.email.lowercase() }
            var bccList =
                (initialParams.prefillBcc + parsedMailto?.bcc.orEmpty())
                    .mapNotNull(::parseAddress)
                    .distinctBy { it.email.lowercase() }
            var subject = initialParams.prefillSubject.ifBlank { parsedMailto?.subject.orEmpty() }
            var body = initialParams.prefillBody.ifBlank { parsedMailto?.body.orEmpty() }
            var quotedText: String? = initialParams.prefillQuotedText
            var draftSignature = ""
            var draftSignaturePlacement: SignaturePlacement? = null
            var draftReplyTo: Address? = null
            var replyToRedirectNotice: ReplyToRedirectNotice? = null
            var draftIncludeFooter = false
            var inReplyToId: String? = if (initialParams.restoreExactPrefill) initialParams.replyToEmailId else null
            var draftEmailId: String? = initialParams.draftEmailId
            var preferredFrom: Address? = null
            var loadedAttachments: List<OutgoingAttachment> = initialParams.sharedAttachments
            var forwardSourceLoadFailed = false
            var loadedBlocks: List<ComposeBlock>? =
                if (initialParams.restoreExactPrefill && initialParams.prefillBlocks.isNotEmpty()) {
                    initialParams.prefillBlocks
                } else {
                    null
                }
            val draftKnownSizes = mutableMapOf<String, Long>()
            var initialMissingAttachmentNames: List<String> = emptyList()
            var initialError: ErrorInfo? = null

            val isOutboxEdit = initialParams.outboxOpId != null && !initialParams.restoreExactPrefill
            if (isOutboxEdit) {
                val hydrated =
                    hydrateDraftContent(
                        html = initialParams.prefillBodyHtml,
                        plainText = initialParams.prefillBody,
                        existingAttachments = loadedAttachments,
                    )
                body = hydrated.body
                if (hydrated.blocks != null) {
                    loadedBlocks = hydrated.blocks
                }
                if (hydrated.inlineAttachments.isNotEmpty()) {
                    loadedAttachments = loadedAttachments + hydrated.inlineAttachments
                    draftKnownSizes.putAll(hydrated.inlineSizes)
                }
                draftSignature = hydrated.signature
                draftSignaturePlacement = hydrated.signaturePlacement
                draftIncludeFooter = hydrated.includeSentFromFooter
                if (quotedText.isNullOrBlank() && !hydrated.quotedText.isNullOrBlank()) {
                    quotedText = hydrated.quotedText
                }
                val prefillEmail = initialParams.prefillFromEmail?.trim()?.takeIf { it.isNotEmpty() }
                if (prefillEmail != null) {
                    preferredFrom =
                        Address(
                            name = initialParams.prefillFromName?.trim()?.takeIf { it.isNotEmpty() },
                            email = prefillEmail,
                        )
                }
            } else if (!initialParams.restoreExactPrefill && initialParams.mode == ComposeMode.EDIT_DRAFT && draftEmailId != null) {
                val threadEmails =
                    if (initialParams.threadId != null) {
                        runSuspendCatching {
                            mailRepository.threadEmails(initialParams.threadId, initialParams.mailboxId)
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                val draftEmail =
                    threadEmails.firstOrNull { it.id == draftEmailId }
                        ?: findReferenceEmail(
                            emailId = draftEmailId,
                            threadId = initialParams.threadId,
                            mailboxId = initialParams.mailboxId,
                        )
                val draftBody = runSuspendCatching { mailRepository.body(draftEmailId) }.getOrNull()

                if (draftEmail != null) {
                    chosenAccount = accounts.firstOrNull { it.id == draftEmail.accountId } ?: chosenAccount
                    preferredFrom = draftEmail.from.firstOrNull()
                    draftReplyTo = draftEmail.replyTo.firstOrNull()
                    toList = draftEmail.to.distinctBy { it.email.lowercase() }
                    ccList = draftEmail.cc.distinctBy { it.email.lowercase() }
                    subject = draftEmail.subject.orEmpty()
                }
                if (draftBody != null) {
                    bccList = draftBody.bcc.distinctBy { it.email.lowercase() }
                    val hydrated =
                        hydrateDraftContent(
                            html = draftBody.html,
                            plainText = draftBody.text,
                            existingAttachments = loadedAttachments,
                        )
                    body = hydrated.body
                    if (hydrated.blocks != null) {
                        loadedBlocks = hydrated.blocks
                    }
                    if (hydrated.inlineAttachments.isNotEmpty()) {
                        loadedAttachments = loadedAttachments + hydrated.inlineAttachments
                        draftKnownSizes.putAll(hydrated.inlineSizes)
                    }
                    draftSignature = hydrated.signature
                    draftSignaturePlacement = hydrated.signaturePlacement
                    draftIncludeFooter = hydrated.includeSentFromFooter
                    if (quotedText.isNullOrBlank() && !hydrated.quotedText.isNullOrBlank()) {
                        quotedText = hydrated.quotedText
                    }
                    if (draftBody.attachments.isNotEmpty()) {
                        val result =
                            extractAttachmentsToCache(
                                emailId = draftEmailId,
                                attachments = draftBody.attachments,
                                cacheSubdir = ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS,
                            )
                        if (result.attachments.isNotEmpty()) {
                            loadedAttachments = (loadedAttachments + result.attachments).distinctBy { it.path }
                            draftKnownSizes.putAll(result.knownSizes)
                        }
                        if (result.failedCount > 0) {
                            initialMissingAttachmentNames =
                                result.failedFilenames
                                    .filter { it.isNotBlank() }
                                    .distinct()
                                    .ifEmpty { List(result.failedCount) { "attachment-${it + 1}" } }
                            initialError = buildDraftAttachmentLoadError(result.failedCount)
                        }
                    }
                }
                // Preserve reply threading when resuming a draft reply inside a conversation thread.
                if (inReplyToId == null) {
                    inReplyToId = threadEmails.lastOrNull { it.id != draftEmailId && !it.isDraft }?.id
                }
            } else {
                // Load reference email for Reply / ReplyAll / Forward unless restoring an exact Undo Send snapshot.
                val refEmailId = initialParams.replyToEmailId
                if (!initialParams.restoreExactPrefill && refEmailId != null && initialParams.mode != ComposeMode.NEW) {
                    val refEmail =
                        findReferenceEmail(
                            emailId = refEmailId,
                            threadId = initialParams.threadId,
                            mailboxId = initialParams.mailboxId,
                        )
                    val refBody =
                        if (initialParams.mode == ComposeMode.FORWARD_AS_ATTACHMENT) {
                            null
                        } else {
                            runSuspendCatching { mailRepository.body(refEmailId) }.getOrNull()
                        }

                    if (refEmail != null) {
                        chosenAccount = accounts.firstOrNull { it.id == refEmail.accountId } ?: chosenAccount
                        val selfEmail = chosenAccount?.email?.lowercase()

                        when (initialParams.mode) {
                            ComposeMode.REPLY -> {
                                inReplyToId = refEmail.id
                                toList =
                                    (refEmail.replyTo.ifEmpty { refEmail.from })
                                        .distinctBy { it.email.lowercase() }
                                val replyToMismatch =
                                    analyzeReplyToMismatch(
                                        from = refEmail.from,
                                        replyTo = refEmail.replyTo,
                                        listId = refEmail.listId,
                                        streamKey = refEmail.streamKey,
                                    )
                                if (replyToMismatch.hasAnyMismatch) {
                                    replyToRedirectNotice =
                                        ReplyToRedirectNotice(
                                            replyToAddresses = toList,
                                            originalFromAddresses = refEmail.from.distinctBy { it.email.lowercase() },
                                            mismatchLevel = replyToMismatch.level,
                                            primaryMismatchedAddress = replyToMismatch.primaryAddress,
                                            additionalMismatchCount = replyToMismatch.additionalMismatchCount,
                                        )
                                }
                                subject = prefixSubject(refEmail.subject.orEmpty(), "Re:")
                                quotedText =
                                    buildQuotedBlock(
                                        email = refEmail,
                                        originalText = extractPlainBodyText(refBody),
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                        quoteStrings = quoteStrings,
                                    )
                            }

                            ComposeMode.REPLY_ALL -> {
                                inReplyToId = refEmail.id
                                val primaryTo = refEmail.replyTo.ifEmpty { refEmail.from }
                                toList = primaryTo.distinctBy { it.email.lowercase() }
                                val replyToMismatch =
                                    analyzeReplyToMismatch(
                                        from = refEmail.from,
                                        replyTo = refEmail.replyTo,
                                        listId = refEmail.listId,
                                        streamKey = refEmail.streamKey,
                                    )
                                if (replyToMismatch.hasAnyMismatch) {
                                    replyToRedirectNotice =
                                        ReplyToRedirectNotice(
                                            replyToAddresses = toList,
                                            originalFromAddresses = refEmail.from.distinctBy { it.email.lowercase() },
                                            mismatchLevel = replyToMismatch.level,
                                            primaryMismatchedAddress = replyToMismatch.primaryAddress,
                                            additionalMismatchCount = replyToMismatch.additionalMismatchCount,
                                        )
                                }
                                val toEmails = toList.map { it.email.lowercase() }.toSet()
                                ccList =
                                    (refEmail.to + refEmail.cc)
                                        .filter { addr ->
                                            val lower = addr.email.lowercase()
                                            lower != selfEmail && lower !in toEmails
                                        }.distinctBy { it.email.lowercase() }
                                subject = prefixSubject(refEmail.subject.orEmpty(), "Re:")
                                quotedText =
                                    buildQuotedBlock(
                                        email = refEmail,
                                        originalText = extractPlainBodyText(refBody),
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                        quoteStrings = quoteStrings,
                                    )
                            }

                            ComposeMode.FORWARD -> {
                                inReplyToId = null
                                toList = emptyList()
                                ccList = emptyList()
                                subject = prefixSubject(refEmail.subject.orEmpty(), "Fwd:")

                                quotedText =
                                    buildForwardedBlock(
                                        email = refEmail,
                                        originalText = extractPlainBodyText(refBody),
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                    )
                                if (refBody != null && refBody.attachments.isNotEmpty()) {
                                    val result =
                                        extractAttachmentsToCache(
                                            emailId = refEmailId,
                                            attachments = refBody.attachments,
                                            cacheSubdir = ComposeAttachmentStaging.SUBDIR_FORWARD_ATTACHMENTS,
                                        )
                                    if (result.attachments.isNotEmpty()) {
                                        loadedAttachments =
                                            (loadedAttachments + result.attachments)
                                                .distinctBy { it.path }
                                        draftKnownSizes.putAll(result.knownSizes)
                                    }
                                    if (result.failedCount > 0) {
                                        initialError =
                                            if (result.failedCount == 1) {
                                                ErrorInfo(
                                                    message = "1 attachment could not be loaded for forwarding.",
                                                    resId = R.string.compose_error_forward_attachment_failed_one,
                                                )
                                            } else {
                                                ErrorInfo(
                                                    message = "${result.failedCount} attachments could not be loaded for forwarding.",
                                                    resId = R.string.compose_error_forward_attachment_failed_many,
                                                    arg = result.failedCount.toString(),
                                                )
                                            }
                                    }
                                }
                            }

                            ComposeMode.FORWARD_AS_ATTACHMENT -> {
                                inReplyToId = null
                                toList = emptyList()
                                ccList = emptyList()
                                subject = prefixSubject(refEmail.subject.orEmpty(), "Fwd:")
                                quotedText = null
                                forwardSourceSubject = refEmail.subject
                                val staged = stageForwardSourceAttachment(emailId = refEmailId, subject = refEmail.subject)
                                if (staged.attachment != null) {
                                    loadedAttachments =
                                        (loadedAttachments + staged.attachment)
                                            .distinctBy { it.path }
                                    staged.knownSize?.let { size ->
                                        draftKnownSizes[staged.attachment.path] = size
                                    }
                                } else {
                                    forwardSourceLoadFailed = true
                                    initialError =
                                        ErrorInfo(
                                            message = "Couldn't load the original .eml source for forwarding.",
                                            resId = R.string.compose_error_forward_source_failed,
                                        )
                                }
                            }

                            ComposeMode.NEW,
                            ComposeMode.EDIT_DRAFT,
                            -> {
                                Unit
                            }
                        }
                    } else if (initialParams.mode == ComposeMode.FORWARD_AS_ATTACHMENT) {
                        inReplyToId = null
                        toList = emptyList()
                        ccList = emptyList()
                        quotedText = null
                        forwardSourceSubject = null
                        val staged = stageForwardSourceAttachment(emailId = refEmailId, subject = null)
                        if (staged.attachment != null) {
                            loadedAttachments =
                                (loadedAttachments + staged.attachment)
                                    .distinctBy { it.path }
                            staged.knownSize?.let { size ->
                                draftKnownSizes[staged.attachment.path] = size
                            }
                        } else {
                            forwardSourceLoadFailed = true
                            initialError =
                                ErrorInfo(
                                    message = "Couldn't load the original .eml source for forwarding.",
                                    resId = R.string.compose_error_forward_source_failed,
                                )
                        }
                    }
                }
            }

            val accountId = chosenAccount?.id
            val baseIdentities = buildFromIdentities(chosenAccount, settings)
            val selectedFrom =
                preferredFrom?.let { target ->
                    baseIdentities.firstOrNull { it.email.equals(target.email, ignoreCase = true) } ?: target
                } ?: initialParams.prefillFromEmail?.let { email ->
                    baseIdentities.firstOrNull { it.email.equals(email, ignoreCase = true) }
                        ?: Address(
                            name = initialParams.prefillFromName?.trim()?.takeIf { it.isNotEmpty() },
                            email = email,
                        )
                } ?: baseIdentities.firstOrNull()
            val fromIdentities =
                if (selectedFrom != null && baseIdentities.none { it.email.equals(selectedFrom.email, ignoreCase = true) }) {
                    listOf(selectedFrom) + baseIdentities
                } else {
                    baseIdentities
                }
            val isEditDraft = initialParams.mode == ComposeMode.EDIT_DRAFT
            val preserveParsedMetadata = isEditDraft || isOutboxEdit
            val activeIdentity = resolveIdentityProfile(chosenAccount, selectedFrom, settings)
            val resolvedReplyTo =
                when {
                    initialParams.restoreExactPrefill -> {
                        initialParams.prefillReplyToEmail
                            ?.trim()
                            ?.takeIf { isValidEmailAddress(it) }
                            ?.let { Address(name = null, email = it) }
                    }

                    draftReplyTo != null -> {
                        draftReplyTo
                    }

                    else -> {
                        resolveReplyToAddress(activeIdentity)
                    }
                }
            val signaturePlacement =
                when {
                    initialParams.restoreExactPrefill && initialParams.prefillSignaturePlacement != null -> {
                        initialParams.prefillSignaturePlacement
                    }

                    preserveParsedMetadata && draftSignaturePlacement != null -> {
                        draftSignaturePlacement
                    }

                    else -> {
                        activeIdentity?.signaturePlacement ?: SignaturePlacement.ABOVE_QUOTE
                    }
                }
            val signature =
                when {
                    initialParams.restoreExactPrefill && initialParams.prefillSignature != null -> initialParams.prefillSignature
                    preserveParsedMetadata -> draftSignature
                    else -> resolveSignatureForMode(activeIdentity, initialParams.mode)
                }
            val includeFooter =
                when {
                    initialParams.restoreExactPrefill && initialParams.prefillIncludeSentFromFooter != null -> {
                        initialParams.prefillIncludeSentFromFooter
                    }

                    preserveParsedMetadata -> {
                        draftIncludeFooter
                    }

                    else -> {
                        settings.sentFromFooter
                    }
                }

            val loadedAttachmentSizes = resolveAttachmentSizesOnIo(loadedAttachments, draftKnownSizes)
            val loadedTotalAttachmentBytes = loadedAttachments.sumOf { loadedAttachmentSizes[it.path] ?: 0L }
            val initialAttachmentError =
                if (loadedTotalAttachmentBytes > MAX_COMPOSE_ATTACHMENT_BYTES) {
                    ErrorInfo(
                        message = "Attachments cannot exceed 25 MB total. Remove a file to continue.",
                        resId = R.string.error_attachments_too_large,
                    )
                } else {
                    buildAttachmentError(
                        rejectedOversized = initialParams.oversizedFilenames,
                        unreadableFilenames = initialParams.unreadableFilenames,
                    )
                }

            val initialBlocks =
                loadedBlocks?.let { blocks ->
                    val loadedPaths = loadedAttachments.mapTo(HashSet()) { it.path }
                    val validBlocks =
                        blocks.filter { block ->
                            block !is ComposeBlock.InlineImage || block.path in loadedPaths
                        }
                    normalizeComposeBlocks(validBlocks)
                }
                    ?: listOf(
                        ComposeBlock.Text(
                            id = INITIAL_TEXT_BLOCK_ID,
                            value = TextFieldValue(text = body, selection = TextRange(body.length)),
                        ),
                    )
            val initialActiveTextBlock =
                initialBlocks.filterIsInstance<ComposeBlock.Text>().first()
            val initialBodyText = blocksToBodyText(initialBlocks)

            val nextState =
                _uiState.value.copy(
                    accounts = accounts,
                    selectedAccountId = accountId,
                    availableFromIdentities = fromIdentities,
                    selectedFrom = selectedFrom,
                    replyTo = resolvedReplyTo,
                    replyToRedirectNotice = replyToRedirectNotice,
                    to = toList,
                    cc = ccList,
                    bcc = bccList,
                    showCcBcc = ccList.isNotEmpty() || bccList.isNotEmpty(),
                    subject = subject,
                    body = initialBodyText,
                    bodyValue = initialActiveTextBlock.value,
                    blocks = initialBlocks,
                    activeTextBlockId = initialActiveTextBlock.id,
                    signature = signature,
                    signaturePlacement = signaturePlacement,
                    includeSentFromFooter = includeFooter,
                    quotedText = quotedText,
                    attachments = loadedAttachments,
                    attachmentSizes = loadedAttachmentSizes,
                    missingAttachmentNames = initialMissingAttachmentNames,
                    forwardSourceLoadFailed = forwardSourceLoadFailed,
                    inReplyToEmailId = inReplyToId,
                    draftEmailId = draftEmailId,
                    outboxOpId = initialParams.outboxOpId,
                    followUpAtMillis = initialParams.prefillFollowUpAtMillis,
                    draftSaveStatus =
                        if (isEditDraft && draftEmailId != null && !initialParams.restoreExactPrefill) {
                            DraftSaveStatus.SAVED
                        } else {
                            DraftSaveStatus.IDLE
                        },
                    error = initialAttachmentError?.message ?: initialError?.message ?: _uiState.value.error,
                    errorResId = initialAttachmentError?.resId ?: initialError?.resId ?: _uiState.value.errorResId,
                    errorArg = initialAttachmentError?.arg ?: initialError?.arg ?: _uiState.value.errorArg,
                    hasUnsavedChanges = initialParams.restoreExactPrefill,
                    status = ComposeStatus.Editing,
                )
            _uiState.value = nextState
            if (isEditDraft && draftEmailId != null && !initialParams.restoreExactPrefill) {
                lastSavedFingerprint = computeFingerprint(nextState)
            }
            syncActiveStagedPaths(nextState.attachments)
            persistState(nextState)
            isInitialized = true
        }
    }

    private data class RestoredAttachmentsResult(
        val attachments: List<OutgoingAttachment>,
        val knownSizes: Map<String, Long> = emptyMap(),
        val missingNames: List<String> = emptyList(),
        val error: ErrorInfo? = null,
    )

    private suspend fun recoverRestoredAttachments(
        restoredAttachments: List<OutgoingAttachment>,
        hasSavedAttachmentsKey: Boolean,
        draftEmailId: String?,
        mode: ComposeMode,
        priorMissingNames: List<String>,
    ): RestoredAttachmentsResult {
        if (!hasSavedAttachmentsKey && mode == ComposeMode.EDIT_DRAFT && draftEmailId != null) {
            val draftBody = runSuspendCatching { mailRepository.body(draftEmailId) }.getOrNull()
            if (draftBody == null) {
                val missing = priorMissingNames.ifEmpty { listOf("draft attachments") }
                return RestoredAttachmentsResult(
                    attachments = emptyList(),
                    missingNames = missing,
                    error = buildMissingAttachmentError(missing),
                )
            }
            if (draftBody.attachments.isNotEmpty()) {
                val extracted =
                    extractAttachmentsToCache(
                        emailId = draftEmailId,
                        attachments = draftBody.attachments,
                        cacheSubdir = ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS,
                    )
                val missing = (priorMissingNames + extracted.failedFilenames).distinct()
                return RestoredAttachmentsResult(
                    attachments = extracted.attachments,
                    knownSizes = extracted.knownSizes,
                    missingNames = missing,
                    error = buildMissingAttachmentError(missing),
                )
            }
            val missing = priorMissingNames.distinct()
            return RestoredAttachmentsResult(
                attachments = emptyList(),
                missingNames = missing,
                error = buildMissingAttachmentError(missing),
            )
        }

        val (present, missingOnDisk) =
            withContext(ioDispatcher) {
                restoredAttachments.partition { isAttachmentFilePresent(it.path) }
            }
        val recovered = mutableListOf<OutgoingAttachment>()
        val knownSizes = mutableMapOf<String, Long>()
        val unresolvedMissing = mutableListOf<String>()

        if (missingOnDisk.isNotEmpty()) {
            val draftBody =
                if (draftEmailId != null) {
                    runSuspendCatching { mailRepository.body(draftEmailId) }.getOrNull()
                } else {
                    null
                }
            if (draftEmailId != null && draftBody != null && draftBody.attachments.isNotEmpty()) {
                val remainingServer = draftBody.attachments.toMutableList()
                val toExtract = mutableListOf<Attachment>()
                for (missing in missingOnDisk) {
                    val matchIdx =
                        remainingServer
                            .indexOfFirst {
                                it.filename == missing.filename && it.mimeType.equals(missing.mimeType, ignoreCase = true)
                            }.takeIf { it >= 0 }
                            ?: remainingServer.indexOfFirst { it.filename == missing.filename }
                    if (matchIdx >= 0) {
                        toExtract += remainingServer.removeAt(matchIdx)
                    } else {
                        unresolvedMissing += missing.filename
                    }
                }
                if (toExtract.isNotEmpty()) {
                    val extracted =
                        extractAttachmentsToCache(
                            emailId = draftEmailId,
                            attachments = toExtract,
                            cacheSubdir = ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS,
                        )
                    recovered += extracted.attachments
                    knownSizes.putAll(extracted.knownSizes)
                    unresolvedMissing += extracted.failedFilenames
                }
            } else {
                unresolvedMissing += missingOnDisk.map { it.filename }
            }
        }

        val finalAttachments = (present + recovered).distinctBy { it.path }
        val finalMissingNames = (priorMissingNames + unresolvedMissing).distinct()
        return RestoredAttachmentsResult(
            attachments = finalAttachments,
            knownSizes = knownSizes,
            missingNames = finalMissingNames,
            error = buildMissingAttachmentError(finalMissingNames),
        )
    }

    private data class ExtractedAttachmentsResult(
        val attachments: List<OutgoingAttachment>,
        val failedCount: Int,
        val knownSizes: Map<String, Long> = emptyMap(),
        val failedFilenames: List<String> = emptyList(),
    )

    private data class StagedForwardSourceResult(
        val attachment: OutgoingAttachment?,
        val knownSize: Long? = null,
    )

    private suspend fun stageForwardSourceAttachment(
        emailId: String,
        subject: String?,
    ): StagedForwardSourceResult {
        val stagingDir =
            withContext(ioDispatcher) {
                File(
                    attachmentCacheDir ?: File(System.getProperty("java.io.tmpdir"), "puremail"),
                    "${ComposeAttachmentStaging.SUBDIR_FORWARD_ATTACHMENTS}/$emailId",
                ).apply { mkdirs() }
            }
        val savedPath =
            runSuspendCatching {
                mailRepository.saveSource(emailId, stagingDir.absolutePath)
            }.onFailure { error ->
                Log.w(TAG, "Failed to save RFC 822 source for email $emailId", error)
            }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        if (savedPath == null) {
            withContext(ioDispatcher) {
                runCatching {
                    val children = stagingDir.listFiles()
                    if (children != null && children.isEmpty()) {
                        stagingDir.delete()
                    }
                }
            }
            return StagedForwardSourceResult(attachment = null)
        }
        val filename = buildForwardAttachmentFilename(subject)
        val diskSize = resolveAttachmentSizeOnIo(savedPath)
        return StagedForwardSourceResult(
            attachment =
                OutgoingAttachment(
                    path = savedPath,
                    filename = filename,
                    mimeType = FORWARD_ATTACHMENT_MIME_TYPE,
                ),
            knownSize = diskSize.takeIf { it > 0L },
        )
    }

    private suspend fun extractAttachmentsToCache(
        emailId: String,
        attachments: List<Attachment>,
        cacheSubdir: String,
    ): ExtractedAttachmentsResult {
        if (attachments.isEmpty()) return ExtractedAttachmentsResult(emptyList(), 0)
        val cacheDir =
            withContext(ioDispatcher) {
                File(
                    attachmentCacheDir ?: File(System.getProperty("java.io.tmpdir"), "puremail"),
                    "$cacheSubdir/$emailId",
                ).apply { mkdirs() }
            }
        val batchResults =
            runSuspendCatching {
                mailRepository.saveAttachments(
                    emailId = emailId,
                    indices = attachments.map { it.index },
                    directory = cacheDir.absolutePath,
                )
            }.onFailure { error ->
                Log.w(TAG, "Failed to extract attachments for email $emailId", error)
            }.getOrNull()
        if (batchResults == null) {
            return ExtractedAttachmentsResult(
                attachments = emptyList(),
                failedCount = attachments.size,
                knownSizes = emptyMap(),
                failedFilenames = attachments.map { it.filename },
            )
        }
        val extracted = mutableListOf<OutgoingAttachment>()
        val knownSizes = mutableMapOf<String, Long>()
        val failedFilenames = mutableListOf<String>()
        var failedCount = 0
        attachments.forEachIndexed { position, att ->
            val result = batchResults.getOrNull(position)
            val savedPath = result?.path
            if (savedPath != null) {
                extracted +=
                    OutgoingAttachment(
                        path = savedPath,
                        filename = att.filename,
                        mimeType = att.mimeType,
                    )
                val diskSize = resolveAttachmentSizeOnIo(savedPath)
                knownSizes[savedPath] = if (diskSize > 0L) diskSize else att.size.toLong().coerceAtLeast(0L)
            } else {
                Log.w(
                    TAG,
                    "Failed to extract attachment ${att.filename} for email $emailId: ${result?.error ?: "missing result"}",
                )
                failedCount++
                failedFilenames += att.filename
            }
        }
        return ExtractedAttachmentsResult(
            attachments = extracted,
            failedCount = failedCount,
            knownSizes = knownSizes,
            failedFilenames = failedFilenames,
        )
    }

    private suspend fun findReferenceEmail(
        emailId: String,
        threadId: String?,
        mailboxId: String?,
    ): EmailSummary? {
        if (threadId != null) {
            val emails =
                runSuspendCatching { mailRepository.threadEmails(threadId, mailboxId) }
                    .getOrDefault(emptyList())
            return emails.firstOrNull { it.id == emailId } ?: emails.lastOrNull()
        }
        return null
    }

    fun selectAccount(accountId: String) {
        val account = _uiState.value.accounts.firstOrNull { it.id == accountId } ?: return
        val settings = settingsRepository.settings.value
        val identities = buildFromIdentities(account, settings)
        val primaryFrom = identities.firstOrNull()
        val identityProfile = resolveIdentityProfile(account, primaryFrom, settings)
        val newReplyTo = resolveReplyToAddress(identityProfile)
        val newPlacement = identityProfile?.signaturePlacement ?: SignaturePlacement.ABOVE_QUOTE
        _uiState.update { current ->
            val updatedSignature = resolveSignatureForIdentitySwitch(current, identityProfile)
            current.copy(
                selectedAccountId = account.id,
                availableFromIdentities = identities,
                selectedFrom = primaryFrom,
                replyTo = newReplyTo,
                signature = updatedSignature,
                signaturePlacement = newPlacement,
                templates = filterTemplatesForAccount(mailRepository.templates.value, account.id),
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(current.draftSaveStatus),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    fun selectFromIdentity(address: Address) {
        val currentState = _uiState.value
        val account = currentState.accounts.firstOrNull { it.id == currentState.selectedAccountId }
        val settings = settingsRepository.settings.value
        val identityProfile = resolveIdentityProfile(account, address, settings)
        val newReplyTo = resolveReplyToAddress(identityProfile)
        val newPlacement = identityProfile?.signaturePlacement ?: currentState.signaturePlacement
        _uiState.update { current ->
            val updatedSignature = resolveSignatureForIdentitySwitch(current, identityProfile)
            current.copy(
                selectedFrom = address,
                replyTo = newReplyTo,
                signature = updatedSignature,
                signaturePlacement = newPlacement,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(current.draftSaveStatus),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    fun setShowCcBcc(show: Boolean) {
        _uiState.update { it.copy(showCcBcc = show) }
        persistState(_uiState.value)
    }

    fun updateRecipientInput(
        field: RecipientField,
        value: String,
    ) {
        // Auto-commit when user types comma, semicolon, or newline
        if (value.endsWith(",") || value.endsWith(";") || value.endsWith("\n")) {
            val token = value.dropLast(1).trim()
            if (token.isNotEmpty()) {
                addRecipientToken(field, token)
            } else {
                val previous = recipientInputFor(_uiState.value, field)
                setFieldInput(field, "")
                if (previous.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            hasUnsavedChanges = true,
                            draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                        )
                    }
                    onDraftContentMutated()
                } else {
                    persistState(_uiState.value)
                }
            }
            return
        }

        val previous = recipientInputFor(_uiState.value, field)
        val changed = previous != value
        setFieldInput(field, value)
        _uiState.update { state ->
            state.copy(
                activeRecipientField = field,
                hasUnsavedChanges = if (changed) true else state.hasUnsavedChanges,
                draftSaveStatus = if (changed) clearedDraftSaveStatus(state.draftSaveStatus) else state.draftSaveStatus,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        if (changed) {
            onDraftContentMutated()
        } else {
            persistState(_uiState.value)
        }
        querySuggestions(value.trim())
    }

    fun commitRecipientInput(
        field: RecipientField,
        reportInvalidError: Boolean = true,
        scheduleAutosaveOnCommit: Boolean = true,
    ): Boolean {
        val raw = recipientInputFor(_uiState.value, field).trim()
        if (raw.isEmpty()) return true
        return addRecipientToken(
            field = field,
            token = raw,
            reportInvalidError = reportInvalidError,
            scheduleAutosaveOnCommit = scheduleAutosaveOnCommit,
        )
    }

    fun selectSuggestion(address: Address) {
        val field = _uiState.value.activeRecipientField
        addRecipient(field, address)
        setFieldInput(field, "")
        suggestionJob?.cancel()
        _uiState.update { it.copy(suggestions = emptyList()) }
        onDraftContentMutated()
    }

    fun onRecipientFieldFocusChanged(
        field: RecipientField,
        focused: Boolean,
    ) {
        if (focused) {
            focusedRecipientFields.add(field)
        } else {
            focusedRecipientFields.remove(field)
        }
        _uiState.update { state ->
            state.copy(
                activeRecipientField = if (focused) field else state.activeRecipientField,
                isRecipientFieldFocused = focusedRecipientFields.isNotEmpty(),
            )
        }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        val previous = _uiState.value.hasContactsPermission
        _uiState.update {
            it.copy(
                hasContactsPermission = granted,
                contactsPermissionRequested = true,
            )
        }
        viewModelScope.launch {
            settingsRepository.setContactsPermissionRequested(true)
        }
        if (granted && !previous) {
            val activeQuery = recipientInputFor(_uiState.value, _uiState.value.activeRecipientField).trim()
            if (activeQuery.length >= 2) {
                querySuggestions(activeQuery, debounceMs = 0L)
            }
        }
    }

    fun refreshContactsPermission() {
        val granted = deviceContactsRepository.hasReadContactsPermission()
        val previous = _uiState.value.hasContactsPermission
        if (granted != previous) {
            _uiState.update { it.copy(hasContactsPermission = granted) }
            if (granted) {
                val activeQuery = recipientInputFor(_uiState.value, _uiState.value.activeRecipientField).trim()
                if (activeQuery.length >= 2) {
                    querySuggestions(activeQuery, debounceMs = 0L)
                }
            }
        }
    }

    fun dismissContactsPermissionBanner() {
        _uiState.update { it.copy(contactsPermissionBannerDismissed = true) }
        viewModelScope.launch {
            settingsRepository.setContactsPermissionBannerDismissed(true)
        }
    }

    fun addPickedContact(
        field: RecipientField,
        address: Address?,
    ) {
        if (address == null) {
            _uiState.update {
                it.copy(
                    error = "Selected contact does not have an email address.",
                    errorResId = R.string.compose_error_contact_no_email,
                    errorArg = null,
                )
            }
            return
        }
        addRecipient(field, address)
        setFieldInput(field, "")
        suggestionJob?.cancel()
        _uiState.update {
            it.copy(
                activeRecipientField = field,
                suggestions = emptyList(),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    fun removeRecipient(
        field: RecipientField,
        email: String,
    ) {
        var removedSnapshot: ComposeUndoAction.RemovedRecipient? = null
        var supersededAttachmentUndo = false
        _uiState.update { state ->
            val currentList = recipientsFor(state, field)
            val index = currentList.indexOfFirst { it.email.equals(email, ignoreCase = true) }
            if (index < 0) return@update state

            val removedAddress = currentList[index]
            supersededAttachmentUndo = state.pendingUndo is ComposeUndoAction.RemovedAttachment
            val undo =
                ComposeUndoAction.RemovedRecipient(
                    id = ++nextUndoId,
                    field = field,
                    address = removedAddress,
                    index = index,
                )
            removedSnapshot = undo
            val updatedList = currentList.toMutableList().apply { removeAt(index) }
            withRecipients(state, field, updatedList).copy(
                pendingUndo = undo,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
            )
        }
        if (removedSnapshot == null) return
        if (supersededAttachmentUndo) {
            val updatedAttachments = _uiState.value.attachments
            viewModelScope.launch {
                syncActiveStagedPaths(updatedAttachments)
            }
        }
        onDraftContentMutated()
    }

    fun switchReplyRecipientsToOriginalFrom() {
        var switched = false
        _uiState.update { state ->
            val notice = state.replyToRedirectNotice ?: return@update state
            val nextTo = notice.originalFromAddresses.distinctBy { it.email.lowercase() }
            if (nextTo.isEmpty()) {
                return@update state.copy(replyToRedirectNotice = null)
            }
            val nextToEmails = nextTo.map { it.email.lowercase() }.toSet()
            val nextCc = state.cc.filterNot { it.email.lowercase() in nextToEmails }
            switched = true
            state.copy(
                to = nextTo,
                cc = nextCc,
                replyToRedirectNotice = null,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
            )
        }
        if (switched) {
            onDraftContentMutated()
        }
    }

    fun moveRecipient(
        from: RecipientField,
        to: RecipientField,
        email: String,
    ) {
        if (from == to) return
        var moved = false
        _uiState.update { state ->
            val sourceList = recipientsFor(state, from)
            val index = sourceList.indexOfFirst { it.email.equals(email, ignoreCase = true) }
            if (index < 0) return@update state

            val address = sourceList[index]
            val updatedSource = sourceList.toMutableList().apply { removeAt(index) }
            val targetList = recipientsFor(state, to)
            val updatedTarget =
                if (targetList.any { it.email.equals(address.email, ignoreCase = true) }) {
                    targetList
                } else {
                    targetList + address
                }
            moved = true
            val afterSource = withRecipients(state, from, updatedSource)
            withRecipients(afterSource, to, updatedTarget).copy(
                showCcBcc = state.showCcBcc || to == RecipientField.CC || to == RecipientField.BCC,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
            )
        }
        if (moved) {
            onDraftContentMutated()
        }
    }

    fun undoPendingRemoval() {
        val undo = _uiState.value.pendingUndo ?: return
        when (undo) {
            is ComposeUndoAction.RemovedRecipient -> {
                _uiState.update { state ->
                    if (state.pendingUndo?.id != undo.id) return@update state
                    val currentList = recipientsFor(state, undo.field)
                    val restoredList =
                        if (currentList.any { it.email.equals(undo.address.email, ignoreCase = true) }) {
                            currentList
                        } else {
                            currentList.toMutableList().apply {
                                add(undo.index.coerceIn(0, size), undo.address)
                            }
                        }
                    withRecipients(state, undo.field, restoredList).copy(
                        showCcBcc =
                            state.showCcBcc ||
                                undo.field == RecipientField.CC ||
                                undo.field == RecipientField.BCC,
                        pendingUndo = null,
                        hasUnsavedChanges = true,
                        draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                    )
                }
                onDraftContentMutated()
            }

            is ComposeUndoAction.RemovedAttachment -> {
                _uiState.update { state ->
                    if (state.pendingUndo?.id != undo.id) return@update state
                    val restoredAttachments =
                        if (state.attachments.any { it.path == undo.attachment.path }) {
                            state.attachments
                        } else {
                            state.attachments.toMutableList().apply {
                                add(undo.index.coerceIn(0, size), undo.attachment)
                            }
                        }
                    val restoredSizes =
                        if (undo.sizeBytes != null) {
                            state.attachmentSizes + (undo.attachment.path to undo.sizeBytes)
                        } else {
                            state.attachmentSizes
                        }
                    state.copy(
                        attachments = restoredAttachments,
                        attachmentSizes = restoredSizes,
                        pendingUndo = null,
                        hasUnsavedChanges = true,
                        draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                    )
                }
                val updatedAttachments = _uiState.value.attachments
                viewModelScope.launch {
                    syncActiveStagedPaths(updatedAttachments)
                }
                onDraftContentMutated()
            }
        }
    }

    fun dismissPendingUndo(undoId: Long? = null) {
        var dismissedAttachmentUndo = false
        _uiState.update { state ->
            val current = state.pendingUndo ?: return@update state
            if (undoId != null && current.id != undoId) return@update state
            dismissedAttachmentUndo = current is ComposeUndoAction.RemovedAttachment
            state.copy(pendingUndo = null)
        }
        if (dismissedAttachmentUndo) {
            val updatedAttachments = _uiState.value.attachments
            viewModelScope.launch {
                syncActiveStagedPaths(updatedAttachments)
            }
        }
    }

    private fun recipientsFor(
        state: ComposeUiState,
        field: RecipientField,
    ): List<Address> =
        when (field) {
            RecipientField.TO -> state.to
            RecipientField.CC -> state.cc
            RecipientField.BCC -> state.bcc
        }

    private fun withRecipients(
        state: ComposeUiState,
        field: RecipientField,
        recipients: List<Address>,
    ): ComposeUiState =
        when (field) {
            RecipientField.TO -> state.copy(to = recipients)
            RecipientField.CC -> state.copy(cc = recipients)
            RecipientField.BCC -> state.copy(bcc = recipients)
        }

    private fun addRecipientToken(
        field: RecipientField,
        token: String,
        reportInvalidError: Boolean = true,
        scheduleAutosaveOnCommit: Boolean = true,
    ): Boolean {
        val parsed = parseAddress(token)
        if (parsed == null) {
            if (reportInvalidError) {
                _uiState.update {
                    it.copy(
                        error = "Invalid email address: $token",
                        errorResId = R.string.compose_error_invalid_email,
                        errorArg = token,
                    )
                }
            }
            return false
        }
        addRecipient(field, parsed)
        setFieldInput(field, "")
        _uiState.update { it.copy(suggestions = emptyList(), error = null, errorResId = null, errorArg = null) }
        if (scheduleAutosaveOnCommit) {
            onDraftContentMutated()
        } else {
            persistState(_uiState.value)
        }
        return true
    }

    private fun addRecipient(
        field: RecipientField,
        address: Address,
    ) {
        _uiState.update { state ->
            when (field) {
                RecipientField.TO -> {
                    if (state.to.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(
                            to = state.to + address,
                            hasUnsavedChanges = true,
                            draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                        )
                    }
                }

                RecipientField.CC -> {
                    if (state.cc.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(
                            cc = state.cc + address,
                            showCcBcc = true,
                            hasUnsavedChanges = true,
                            draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                        )
                    }
                }

                RecipientField.BCC -> {
                    if (state.bcc.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(
                            bcc = state.bcc + address,
                            showCcBcc = true,
                            hasUnsavedChanges = true,
                            draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                        )
                    }
                }
            }
        }
    }

    private fun recipientInputFor(
        state: ComposeUiState,
        field: RecipientField,
    ): String =
        when (field) {
            RecipientField.TO -> state.toInput
            RecipientField.CC -> state.ccInput
            RecipientField.BCC -> state.bccInput
        }

    private fun clearedDraftSaveStatus(current: DraftSaveStatus): DraftSaveStatus =
        if (current == DraftSaveStatus.SAVED || current == DraftSaveStatus.SAVED_LOCALLY) {
            DraftSaveStatus.IDLE
        } else {
            current
        }

    private fun setFieldInput(
        field: RecipientField,
        value: String,
    ) {
        _uiState.update { state ->
            when (field) {
                RecipientField.TO -> state.copy(toInput = value)
                RecipientField.CC -> state.copy(ccInput = value)
                RecipientField.BCC -> state.copy(bccInput = value)
            }
        }
    }

    private fun querySuggestions(
        query: String,
        debounceMs: Long = SUGGESTION_DEBOUNCE_MS,
    ) {
        suggestionJob?.cancel()
        if (query.length < 2) {
            _uiState.update { it.copy(suggestions = emptyList()) }
            return
        }
        suggestionJob =
            viewModelScope.launch {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val merged =
                    coroutineScope {
                        val recentDeferred =
                            async {
                                runSuspendCatching {
                                    mailRepository.suggestAddresses(query, limit = MAX_RECIPIENT_SUGGESTIONS)
                                }.getOrDefault(emptyList())
                            }
                        val contactsDeferred =
                            async {
                                val currentState = _uiState.value
                                if (currentState.deviceContactsSuggestionsEnabled &&
                                    currentState.hasContactsPermission
                                ) {
                                    runSuspendCatching {
                                        deviceContactsRepository.searchContacts(
                                            query = query,
                                            limit = MAX_RECIPIENT_SUGGESTIONS,
                                        )
                                    }.getOrDefault(emptyList())
                                } else {
                                    emptyList()
                                }
                            }
                        mergeRecipientSuggestions(
                            recent = recentDeferred.await(),
                            deviceContacts = contactsDeferred.await(),
                            limit = MAX_RECIPIENT_SUGGESTIONS,
                        )
                    }
                _uiState.update { it.copy(suggestions = merged) }
            }
    }

    fun updateSubject(value: String) {
        _uiState.update {
            val keepMissingError = it.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
            it.copy(
                subject = value,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                error = if (keepMissingError) it.error else null,
                errorResId = if (keepMissingError) it.errorResId else null,
                errorArg = if (keepMissingError) it.errorArg else null,
            )
        }
        onDraftContentMutated()
    }

    fun updateBody(value: String) {
        updateBodyValue(TextFieldValue(text = value, selection = TextRange(value.length)))
    }

    fun setActiveTextBlock(blockId: String) {
        val current = _uiState.value
        val target = current.blocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == blockId } ?: return
        if (current.activeTextBlockId == target.id && current.bodyValue == target.value) return
        _uiState.update {
            it.copy(
                activeTextBlockId = target.id,
                bodyValue = target.value,
            )
        }
    }

    fun updateBodyValue(value: TextFieldValue) {
        updateTextBlockValue(_uiState.value.activeTextBlock.id, value)
    }

    fun updateTextBlockValue(
        blockId: String,
        value: TextFieldValue,
    ) {
        val state = _uiState.value
        val targetIndex = state.blocks.indexOfFirst { it is ComposeBlock.Text && it.id == blockId }
        val resolvedIndex =
            if (targetIndex >= 0) {
                targetIndex
            } else {
                state.blocks.indexOfFirst { it is ComposeBlock.Text }
            }
        if (resolvedIndex < 0) return
        val prevBlock = state.blocks[resolvedIndex] as ComposeBlock.Text
        val prev = prevBlock.value
        val normalized = ComposeRichText.handleBodyEdit(prev, value)
        if (prev.text != normalized.text) {
            pushBodyHistory(state)
            val updatedBlocks =
                state.blocks.toMutableList().apply {
                    this[resolvedIndex] = prevBlock.copy(value = normalized)
                }
            val combinedBody = blocksToBodyText(updatedBlocks)
            _uiState.update {
                val keepMissingError = it.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
                it.copy(
                    body = combinedBody,
                    bodyValue = normalized,
                    blocks = updatedBlocks,
                    activeTextBlockId = prevBlock.id,
                    canUndoBody = bodyHistory.isNotEmpty(),
                    hasUnsavedChanges = true,
                    draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                    error = if (keepMissingError) it.error else null,
                    errorResId = if (keepMissingError) it.errorResId else null,
                    errorArg = if (keepMissingError) it.errorArg else null,
                )
            }
            onDraftContentMutated()
        } else if (prev.selection != normalized.selection || prev.composition != normalized.composition || state.activeTextBlockId != prevBlock.id) {
            val updatedBlocks =
                state.blocks.toMutableList().apply {
                    this[resolvedIndex] = prevBlock.copy(value = normalized)
                }
            _uiState.update {
                it.copy(
                    bodyValue = normalized,
                    blocks = updatedBlocks,
                    activeTextBlockId = prevBlock.id,
                )
            }
        }
    }

    fun applyFormat(action: ComposeFormatAction) {
        val state = _uiState.value
        val activeBlock = state.activeTextBlock
        val formatted = ComposeRichText.applyFormat(activeBlock.value, action)
        applyFormattedActiveBlock(state, activeBlock, formatted)
    }

    fun applyTextColor(color: ComposeTextColor) {
        val state = _uiState.value
        val activeBlock = state.activeTextBlock
        val formatted = ComposeRichText.applyTextColor(activeBlock.value, color)
        applyFormattedActiveBlock(state, activeBlock, formatted)
    }

    private fun applyFormattedActiveBlock(
        state: ComposeUiState,
        activeBlock: ComposeBlock.Text,
        formatted: TextFieldValue,
    ) {
        val changed = formatted.text != activeBlock.value.text
        if (changed) {
            pushBodyHistory(state)
        }
        val updatedBlocks =
            state.blocks.map { block ->
                if (block is ComposeBlock.Text && block.id == activeBlock.id) {
                    block.copy(value = formatted)
                } else {
                    block
                }
            }
        val combinedBody = blocksToBodyText(updatedBlocks)
        _uiState.update {
            it.copy(
                body = combinedBody,
                bodyValue = formatted,
                blocks = updatedBlocks,
                activeTextBlockId = activeBlock.id,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = it.hasUnsavedChanges || changed,
                draftSaveStatus = if (changed) clearedDraftSaveStatus(it.draftSaveStatus) else it.draftSaveStatus,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        if (changed) {
            onDraftContentMutated()
        }
    }

    fun insertLink(
        label: String,
        url: String,
    ) {
        if (url.isBlank()) return
        val state = _uiState.value
        val activeBlock = state.activeTextBlock
        pushBodyHistory(state)
        val formatted = ComposeRichText.insertLinkWithDetails(activeBlock.value, label, url)
        val updatedBlocks =
            state.blocks.map { block ->
                if (block is ComposeBlock.Text && block.id == activeBlock.id) {
                    block.copy(value = formatted)
                } else {
                    block
                }
            }
        val combinedBody = blocksToBodyText(updatedBlocks)
        _uiState.update {
            it.copy(
                body = combinedBody,
                bodyValue = formatted,
                blocks = updatedBlocks,
                activeTextBlockId = activeBlock.id,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    private data class InlinePhotoStageOutcome(
        val blockId: String,
        val filename: String,
        val result: ComposeInlineImageProcessor.StreamStageResult,
        val destPathRef: AtomicReference<String?>,
    )

    private data class QueuedInlinePhotoEntry(
        val blockId: String,
        val placeholder: ComposeBlock.PendingInlineImage,
        val task: ActiveStagingTask,
        val deferred: Deferred<InlinePhotoStageOutcome>,
    )

    private fun resolveInlineImagesStagingDir(): File =
        attachmentCacheDir?.let { ComposeAttachmentStaging.inlineImagesDir(it) }
            ?: File(System.getProperty("java.io.tmpdir"), ComposeAttachmentStaging.SUBDIR_INLINE_IMAGES).apply { mkdirs() }

    fun insertInlinePhotoUris(uris: List<Uri>) {
        if (uris.isEmpty()) return

        val state = _uiState.value
        pushBodyHistory(state)

        val activeBlock = state.activeTextBlock
        val activeIndex = state.blocks.indexOfFirst { it.id == activeBlock.id }.coerceAtLeast(0)
        val rawText = activeBlock.value.text
        val splitPos =
            activeBlock.value.selection.min
                .coerceIn(0, rawText.length)
        val beforeText = rawText.substring(0, splitPos).trimEnd('\n')
        val afterText = rawText.substring(splitPos).trimStart('\n')

        val beforeBlock = activeBlock.copy(value = TextFieldValue(beforeText, TextRange(beforeText.length)))
        val afterBlock = ComposeBlock.Text(value = TextFieldValue(afterText, TextRange(0)))

        val queuedEntries =
            uris.map { uri ->
                val blockId = newComposeBlockId()
                val placeholder = ComposeBlock.PendingInlineImage(id = blockId)
                val destPathRef = AtomicReference<String?>(null)
                val deferred =
                    viewModelScope.async(start = CoroutineStart.LAZY) {
                        stageSingleInlinePhoto(
                            blockId = blockId,
                            uri = uri,
                            destPathRef = destPathRef,
                        )
                    }
                QueuedInlinePhotoEntry(
                    blockId = blockId,
                    placeholder = placeholder,
                    task = ActiveStagingTask(job = deferred, destPath = destPathRef),
                    deferred = deferred,
                )
            }

        val updatedBlocks =
            buildList {
                addAll(state.blocks.subList(0, activeIndex))
                add(beforeBlock)
                addAll(queuedEntries.map { it.placeholder })
                add(afterBlock)
                if (activeIndex + 1 < state.blocks.size) {
                    addAll(state.blocks.subList(activeIndex + 1, state.blocks.size))
                }
            }
        val normalizedBlocks = normalizeComposeBlocks(updatedBlocks)
        val nextActiveBlock =
            normalizedBlocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == afterBlock.id }
                ?: normalizedBlocks.filterIsInstance<ComposeBlock.Text>().last()
        val combinedBody = blocksToBodyText(normalizedBlocks)

        _uiState.update {
            it.copy(
                body = combinedBody,
                bodyValue = nextActiveBlock.value,
                blocks = normalizedBlocks,
                activeTextBlockId = nextActiveBlock.id,
                canUndoBody = bodyHistory.isNotEmpty(),
                pendingForgottenAttachmentAction = null,
            )
        }

        for (entry in queuedEntries) {
            inlinePhotoStagingTasks[entry.blockId] = entry.task
        }
        for (entry in queuedEntries) {
            entry.deferred.start()
        }

        viewModelScope.launch {
            commitInlinePhotoBatchInOrder(queuedEntries)
        }
    }

    fun cancelPendingInlineImage(blockId: String) {
        val task = inlinePhotoStagingTasks.remove(blockId)
        task?.job?.cancel()
        removePendingInlineBlockFromState(blockId)
        val partialPath = task?.destPath?.get()
        if (partialPath != null) {
            sessionStagedPaths.remove(partialPath)
            operationScope.launch(ioDispatcher) {
                deletePartialStagingFiles(listOf(partialPath))
                syncActiveStagedPaths(_uiState.value.attachments)
            }
        }
        if (!_uiState.value.isStagingAttachments && isInitialized && _uiState.value.hasUnsavedChanges) {
            scheduleAutosave()
        }
    }

    private suspend fun stageSingleInlinePhoto(
        blockId: String,
        uri: Uri,
        destPathRef: AtomicReference<String?>,
    ): InlinePhotoStageOutcome {
        var filename = "photo.jpg"
        return try {
            stagingSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val (destDir, metadata) =
                    withContext(ioDispatcher) {
                        val dir = resolveInlineImagesStagingDir()
                        val meta = runCatching { attachmentUriReader.queryMetadata(uri) }.getOrNull()
                        dir to meta
                    }
                currentCoroutineContext().ensureActive()
                filename = sanitizeAttachmentFilename(metadata?.filename ?: "photo.jpg")
                val mimeType = metadata?.mimeType?.takeIf { it.isNotBlank() } ?: "image/jpeg"

                _uiState.update { state ->
                    if (state.blocks.none { it is ComposeBlock.PendingInlineImage && it.id == blockId }) {
                        state
                    } else {
                        state.copy(
                            blocks =
                                state.blocks.map { block ->
                                    if (block is ComposeBlock.PendingInlineImage && block.id == blockId) {
                                        block.copy(filename = filename)
                                    } else {
                                        block
                                    }
                                },
                        )
                    }
                }

                val stageResult =
                    withContext(ioDispatcher) {
                        val ioContext = coroutineContext
                        ComposeInlineImageProcessor.processAndStageStreamResult(
                            openStream = { attachmentUriReader.openInputStream(uri) },
                            originalFilename = filename,
                            originalMimeType = mimeType,
                            destDir = destDir,
                            declaredSizeBytes = metadata?.declaredSizeBytes,
                            onDestFileCreated = { file ->
                                destPathRef.set(file.absolutePath)
                                sessionStagedPaths.add(file.absolutePath)
                            },
                            checkCancelled = {
                                ioContext.ensureActive()
                            },
                        )
                    }

                currentCoroutineContext().ensureActive()
                InlinePhotoStageOutcome(
                    blockId = blockId,
                    filename = filename,
                    result = stageResult,
                    destPathRef = destPathRef,
                )
            }
        } catch (cancelled: CancellationException) {
            cleanupFailedInlinePhotoFile(blockId, destPathRef.get())
            removePendingInlineBlockFromState(blockId)
            throw cancelled
        } catch (_: Exception) {
            cleanupFailedInlinePhotoFile(blockId, destPathRef.get())
            InlinePhotoStageOutcome(
                blockId = blockId,
                filename = filename,
                result = ComposeInlineImageProcessor.StreamStageResult.Unreadable,
                destPathRef = destPathRef,
            )
        }
    }

    private suspend fun commitInlinePhotoBatchInOrder(queuedEntries: List<QueuedInlinePhotoEntry>) {
        val rejectedOversized = mutableListOf<String>()
        val unreadableFilenames = mutableListOf<String>()
        var anyAccepted = false
        var latestAttachmentsSnapshot: List<OutgoingAttachment>? = null

        for (entry in queuedEntries) {
            val outcome =
                try {
                    entry.deferred.await()
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) {
                        throw cancelled
                    }
                    continue
                }

            val blockId = outcome.blockId
            if (!inlinePhotoStagingTasks.containsKey(blockId)) {
                val path =
                    (outcome.result as? ComposeInlineImageProcessor.StreamStageResult.Success)?.image?.file?.absolutePath
                        ?: outcome.destPathRef.get()
                cleanupFailedInlinePhotoFile(blockId, path)
                continue
            }

            when (val stageResult = outcome.result) {
                ComposeInlineImageProcessor.StreamStageResult.Unreadable -> {
                    cleanupFailedInlinePhotoFile(blockId, outcome.destPathRef.get())
                    unreadableFilenames.add(outcome.filename)
                    removePendingInlineBlockFromState(blockId = blockId)
                }

                ComposeInlineImageProcessor.StreamStageResult.Oversized -> {
                    cleanupFailedInlinePhotoFile(blockId, outcome.destPathRef.get())
                    rejectedOversized.add(outcome.filename)
                    removePendingInlineBlockFromState(blockId = blockId)
                }

                is ComposeInlineImageProcessor.StreamStageResult.Success -> {
                    val processed = stageResult.image
                    outcome.destPathRef.set(processed.file.absolutePath)
                    sessionStagedPaths.add(processed.file.absolutePath)
                    inlinePhotoStagingTasks.remove(blockId)

                    var accepted = false
                    var updatedAttachmentsSnapshot: List<OutgoingAttachment> = emptyList()
                    _uiState.update { state ->
                        accepted = false
                        val blockIndex =
                            state.blocks.indexOfFirst { it is ComposeBlock.PendingInlineImage && it.id == blockId }
                        if (blockIndex < 0) {
                            state
                        } else if (state.totalAttachmentBytes + processed.sizeBytes > MAX_COMPOSE_ATTACHMENT_BYTES) {
                            val remainingBlocks = normalizeComposeBlocks(state.blocks.filterNot { it.id == blockId })
                            val nextActiveBlock = resolveActiveTextBlock(remainingBlocks, state.activeTextBlockId)
                            state.copy(
                                body = blocksToBodyText(remainingBlocks),
                                bodyValue = nextActiveBlock.value,
                                blocks = remainingBlocks,
                                activeTextBlockId = nextActiveBlock.id,
                            )
                        } else {
                            accepted = true
                            val pending = state.blocks[blockIndex] as ComposeBlock.PendingInlineImage
                            val imageBlock =
                                ComposeBlock.InlineImage(
                                    id = pending.id,
                                    contentId = processed.contentId,
                                    path = processed.file.absolutePath,
                                    filename = processed.filename,
                                    mimeType = processed.mimeType,
                                    sizeBytes = processed.sizeBytes,
                                    displaySize = pending.displaySize,
                                )
                            val updatedBlocks =
                                state.blocks.toMutableList().apply {
                                    set(blockIndex, imageBlock)
                                }
                            val normalizedBlocks = normalizeComposeBlocks(updatedBlocks)
                            val nextActiveBlock = resolveActiveTextBlock(normalizedBlocks, state.activeTextBlockId)
                            val inlineAttachment =
                                OutgoingAttachment(
                                    path = processed.file.absolutePath,
                                    filename = processed.filename,
                                    mimeType = processed.mimeType,
                                    contentId = processed.contentId,
                                    isInline = true,
                                )
                            val updatedAttachments =
                                pruneOrphanedInlineAttachments(
                                    state.attachments + inlineAttachment,
                                    normalizedBlocks,
                                )
                            updatedAttachmentsSnapshot = updatedAttachments
                            val updatedSizes =
                                state.attachmentSizes +
                                    (inlineAttachment.path to processed.sizeBytes.coerceAtLeast(0L))
                            state.copy(
                                body = blocksToBodyText(normalizedBlocks),
                                bodyValue = nextActiveBlock.value,
                                blocks = normalizedBlocks,
                                activeTextBlockId = nextActiveBlock.id,
                                attachments = updatedAttachments,
                                attachmentSizes = updatedSizes,
                                canUndoBody = bodyHistory.isNotEmpty(),
                                hasUnsavedChanges = true,
                                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                                error = null,
                                errorResId = null,
                                errorArg = null,
                            )
                        }
                    }

                    if (!accepted) {
                        rejectedOversized.add(processed.filename)
                        cleanupFailedInlinePhotoFile(blockId, processed.file.absolutePath)
                    } else {
                        anyAccepted = true
                        latestAttachmentsSnapshot = updatedAttachmentsSnapshot
                    }
                }
            }
        }

        if (rejectedOversized.isNotEmpty() || unreadableFilenames.isNotEmpty()) {
            val err =
                buildAttachmentError(
                    rejectedOversized = rejectedOversized,
                    unreadableFilenames = unreadableFilenames,
                )
            if (err != null) {
                _uiState.update { state ->
                    state.copy(
                        error = err.message,
                        errorResId = err.resId,
                        errorArg = err.arg,
                    )
                }
            }
        }

        if (anyAccepted) {
            val snapshot = latestAttachmentsSnapshot
            if (snapshot != null) {
                viewModelScope.launch(ioDispatcher) {
                    syncActiveStagedPaths(snapshot)
                }
            }
            onDraftContentMutated()
        }
    }

    private fun removePendingInlineBlockFromState(
        blockId: String,
        oversizedFilename: String? = null,
        unreadableFilename: String? = null,
    ) {
        val err =
            if (oversizedFilename != null || unreadableFilename != null) {
                buildAttachmentError(
                    rejectedOversized = listOfNotNull(oversizedFilename),
                    unreadableFilenames = listOfNotNull(unreadableFilename),
                )
            } else {
                null
            }
        _uiState.update { state ->
            val hasPending = state.blocks.any { it is ComposeBlock.PendingInlineImage && it.id == blockId }
            if (!hasPending && err == null) {
                state
            } else {
                val remainingBlocks =
                    if (hasPending) {
                        normalizeComposeBlocks(state.blocks.filterNot { it.id == blockId })
                    } else {
                        state.blocks
                    }
                val nextActiveBlock = resolveActiveTextBlock(remainingBlocks, state.activeTextBlockId)
                state.copy(
                    body = blocksToBodyText(remainingBlocks),
                    bodyValue = nextActiveBlock.value,
                    blocks = remainingBlocks,
                    activeTextBlockId = nextActiveBlock.id,
                    error = err?.message ?: state.error,
                    errorResId = err?.resId ?: state.errorResId,
                    errorArg = err?.arg ?: state.errorArg,
                )
            }
        }
    }

    private suspend fun cleanupFailedInlinePhotoFile(
        blockId: String,
        path: String?,
    ) {
        inlinePhotoStagingTasks.remove(blockId)
        if (path == null) return
        sessionStagedPaths.remove(path)
        withContext(NonCancellable + ioDispatcher) {
            deletePartialStagingFiles(listOf(path))
            syncActiveStagedPaths(_uiState.value.attachments)
        }
    }

    private fun resolveActiveTextBlock(
        blocks: List<ComposeBlock>,
        preferredId: String,
    ): ComposeBlock.Text =
        blocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == preferredId }
            ?: blocks.filterIsInstance<ComposeBlock.Text>().first()

    fun resizeInlineImage(
        blockId: String,
        size: InlineImageDisplaySize,
    ) {
        val state = _uiState.value
        val existing = state.blocks.filterIsInstance<ComposeBlock.InlineImage>().firstOrNull { it.id == blockId } ?: return
        if (existing.displaySize == size) return
        pushBodyHistory(state)
        val updatedBlocks =
            state.blocks.map { block ->
                if (block is ComposeBlock.InlineImage && block.id == blockId) {
                    block.copy(displaySize = size)
                } else {
                    block
                }
            }
        _uiState.update {
            it.copy(
                blocks = updatedBlocks,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
            )
        }
        onDraftContentMutated()
    }

    fun cycleInlineImageSize(blockId: String) {
        val existing =
            _uiState.value.blocks
                .filterIsInstance<ComposeBlock.InlineImage>()
                .firstOrNull { it.id == blockId } ?: return
        resizeInlineImage(blockId, existing.displaySize.next())
    }

    fun removeInlineImage(blockId: String) {
        val state = _uiState.value
        if (state.blocks.none { it is ComposeBlock.InlineImage && it.id == blockId }) return
        pushBodyHistory(state)

        val remainingBlocks = normalizeComposeBlocks(state.blocks.filterNot { it.id == blockId })
        val nextActiveBlock =
            remainingBlocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == state.activeTextBlockId }
                ?: remainingBlocks.filterIsInstance<ComposeBlock.Text>().first()
        val combinedBody = blocksToBodyText(remainingBlocks)
        val updatedAttachments = pruneOrphanedInlineAttachments(state.attachments, remainingBlocks)
        val remainingPaths = updatedAttachments.map { it.path }.toSet()
        val updatedSizes = state.attachmentSizes.filterKeys { it in remainingPaths }

        _uiState.update {
            it.copy(
                body = combinedBody,
                bodyValue = nextActiveBlock.value,
                blocks = remainingBlocks,
                activeTextBlockId = nextActiveBlock.id,
                attachments = updatedAttachments,
                attachmentSizes = updatedSizes,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            syncActiveStagedPaths(updatedAttachments)
        }
        onDraftContentMutated()
    }

    fun undoBody() {
        val previous = bodyHistory.removeLastOrNull() ?: return
        val current = _uiState.value
        val restoredBlocks = normalizeComposeBlocks(previous.blocks)
        val activeBlock =
            restoredBlocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == previous.activeTextBlockId }
                ?: restoredBlocks.filterIsInstance<ComposeBlock.Text>().first()
        val restoredAttachments =
            pruneOrphanedInlineAttachments(
                current.regularAttachments + previous.inlineAttachments,
                restoredBlocks,
            )
        val restoredSizes =
            current.attachmentSizes +
                restoredBlocks
                    .filterIsInstance<ComposeBlock.InlineImage>()
                    .associate { it.path to it.sizeBytes }
        val combinedBody = blocksToBodyText(restoredBlocks)
        _uiState.update {
            it.copy(
                body = combinedBody,
                bodyValue = activeBlock.value,
                blocks = restoredBlocks,
                activeTextBlockId = activeBlock.id,
                attachments = restoredAttachments,
                attachmentSizes = restoredSizes,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
            )
        }
        onDraftContentMutated()
    }

    fun openTemplatePicker() {
        _uiState.update {
            it.copy(
                showTemplatePicker = true,
                templateSearchQuery = "",
                templates = filterTemplatesForAccount(mailRepository.templates.value, it.selectedAccountId),
            )
        }
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshTemplates() }
        }
    }

    fun dismissTemplatePicker() {
        _uiState.update { it.copy(showTemplatePicker = false) }
    }

    fun updateTemplateSearchQuery(query: String) {
        _uiState.update { it.copy(templateSearchQuery = query) }
    }

    fun selectTemplate(template: EmailTemplate) {
        val placeholders = TemplatePlaceholders.extract(template.subject, template.body)
        if (placeholders.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    showTemplatePicker = false,
                    pendingPlaceholderTemplate = template,
                )
            }
        } else {
            _uiState.update { it.copy(showTemplatePicker = false) }
            prepareTemplateInsertion(
                template = template,
                resolvedSubject = template.subject,
                resolvedBody = template.body,
            )
        }
    }

    fun dismissPlaceholderPrompt() {
        _uiState.update { it.copy(pendingPlaceholderTemplate = null) }
    }

    fun confirmPlaceholderValues(values: Map<String, String>) {
        val template = _uiState.value.pendingPlaceholderTemplate ?: return
        val resolvedSubject = template.subject?.let { TemplatePlaceholders.substitute(it, values) }
        val resolvedBody = TemplatePlaceholders.substitute(template.body, values)
        _uiState.update { it.copy(pendingPlaceholderTemplate = null) }
        prepareTemplateInsertion(
            template = template,
            resolvedSubject = resolvedSubject,
            resolvedBody = resolvedBody,
        )
    }

    private fun prepareTemplateInsertion(
        template: EmailTemplate,
        resolvedSubject: String?,
        resolvedBody: String,
    ) {
        val normalizedSubject = resolvedSubject?.trim()?.takeIf { it.isNotEmpty() }
        val currentSubject = _uiState.value.subject
        if (normalizedSubject != null && currentSubject.isNotBlank() && currentSubject.trim() != normalizedSubject) {
            _uiState.update {
                it.copy(
                    pendingSubjectReplaceConfirmation =
                        PendingTemplateInsertion(
                            template = template,
                            resolvedSubject = normalizedSubject,
                            resolvedBody = resolvedBody,
                        ),
                )
            }
        } else {
            applyTemplateInsertion(
                template = template,
                resolvedSubject = normalizedSubject,
                resolvedBody = resolvedBody,
                replaceSubject = currentSubject.isBlank() && normalizedSubject != null,
            )
        }
    }

    fun dismissSubjectReplaceConfirmation() {
        _uiState.update { it.copy(pendingSubjectReplaceConfirmation = null) }
    }

    fun confirmSubjectReplacement(replaceSubject: Boolean) {
        val pending = _uiState.value.pendingSubjectReplaceConfirmation ?: return
        _uiState.update { it.copy(pendingSubjectReplaceConfirmation = null) }
        applyTemplateInsertion(
            template = pending.template,
            resolvedSubject = pending.resolvedSubject,
            resolvedBody = pending.resolvedBody,
            replaceSubject = replaceSubject,
        )
    }

    private fun applyTemplateInsertion(
        template: EmailTemplate,
        resolvedSubject: String?,
        resolvedBody: String,
        replaceSubject: Boolean,
    ) {
        val state = _uiState.value
        val activeBlock = state.activeTextBlock
        val current = activeBlock.value
        val start = current.selection.min.coerceIn(0, current.text.length)
        val end = current.selection.max.coerceIn(start, current.text.length)
        val updatedText =
            buildString(current.text.length - (end - start) + resolvedBody.length) {
                append(current.text, 0, start)
                append(resolvedBody)
                append(current.text, end, current.text.length)
            }
        val newCursor = start + resolvedBody.length
        val updatedBodyValue =
            TextFieldValue(
                text = updatedText,
                selection = TextRange(newCursor),
            )
        val bodyChanged = updatedText != current.text
        if (bodyChanged) {
            pushBodyHistory(state)
        }
        val updatedBlocks =
            state.blocks.map { block ->
                if (block is ComposeBlock.Text && block.id == activeBlock.id) {
                    block.copy(value = updatedBodyValue)
                } else {
                    block
                }
            }
        val combinedBody = blocksToBodyText(updatedBlocks)
        val shouldApplySubject = replaceSubject && !resolvedSubject.isNullOrBlank()
        _uiState.update { uiState ->
            uiState.copy(
                subject = if (shouldApplySubject) resolvedSubject.orEmpty() else uiState.subject,
                body = combinedBody,
                bodyValue = updatedBodyValue,
                blocks = updatedBlocks,
                activeTextBlockId = activeBlock.id,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = uiState.hasUnsavedChanges || bodyChanged || shouldApplySubject,
                draftSaveStatus =
                    if (bodyChanged || shouldApplySubject) {
                        clearedDraftSaveStatus(uiState.draftSaveStatus)
                    } else {
                        uiState.draftSaveStatus
                    },
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        if (bodyChanged || shouldApplySubject) {
            onDraftContentMutated()
        }
        viewModelScope.launch {
            runSuspendCatching { mailRepository.incrementTemplateUsage(template.id) }
        }
    }

    fun openSaveTemplateDialog() {
        _uiState.update {
            it.copy(
                showTemplatePicker = false,
                showSaveTemplateDialog = true,
            )
        }
    }

    fun dismissSaveTemplateDialog() {
        _uiState.update { it.copy(showSaveTemplateDialog = false) }
    }

    fun saveAsTemplate(
        title: String,
        subject: String?,
        body: String,
        scopeToCurrentAccount: Boolean,
    ) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return
        val accountId = if (scopeToCurrentAccount) _uiState.value.selectedAccountId else null
        _uiState.update { it.copy(showSaveTemplateDialog = false) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.createTemplate(
                    title = trimmedTitle,
                    subject = subject?.trim()?.takeIf { it.isNotEmpty() },
                    body = body,
                    accountId = accountId,
                )
            }.onSuccess {
                _uiState.update { it.copy(templateFeedbackResId = R.string.compose_template_saved_toast) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        error = err.message,
                        errorResId = R.string.compose_template_save_failed,
                    )
                }
            }
        }
    }

    fun clearTemplateFeedback() {
        _uiState.update { it.copy(templateFeedbackResId = null) }
    }

    fun updateQuotedText(text: String) {
        val normalized = text.takeIf { it.isNotEmpty() }
        if (_uiState.value.quotedText == normalized) return
        _uiState.update {
            val keepMissingError = it.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
            it.copy(
                quotedText = normalized,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                error = if (keepMissingError) it.error else null,
                errorResId = if (keepMissingError) it.errorResId else null,
                errorArg = if (keepMissingError) it.errorArg else null,
            )
        }
        onDraftContentMutated()
    }

    fun clearQuotedText() {
        if (_uiState.value.quotedText == null) return
        _uiState.update {
            val keepMissingError = it.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
            it.copy(
                quotedText = null,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(it.draftSaveStatus),
                error = if (keepMissingError) it.error else null,
                errorResId = if (keepMissingError) it.errorResId else null,
                errorArg = if (keepMissingError) it.errorArg else null,
            )
        }
        onDraftContentMutated()
    }

    private fun pushBodyHistory(state: ComposeUiState) {
        if (bodyHistory.size >= 40) bodyHistory.removeFirst()
        val stableBlocks =
            normalizeComposeBlocks(
                state.blocks.filterNot { it is ComposeBlock.PendingInlineImage },
            )
        val stableActiveId =
            stableBlocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == state.activeTextBlockId }?.id
                ?: stableBlocks.filterIsInstance<ComposeBlock.Text>().first().id
        bodyHistory.addLast(
            BodyHistorySnapshot(
                blocks = stableBlocks,
                activeTextBlockId = stableActiveId,
                inlineAttachments = state.inlineAttachments,
            ),
        )
    }

    private data class MaterializedDraftBlocks(
        val blocks: List<ComposeBlock>,
        val inlineAttachments: List<OutgoingAttachment>,
        val inlineSizes: Map<String, Long>,
    )

    private suspend fun materializeParsedDraftBlocks(
        parsedBlocks: List<ParsedDraftBlock>,
        existingAttachments: List<OutgoingAttachment>,
    ): MaterializedDraftBlocks =
        withContext(ioDispatcher) {
            val destDir =
                attachmentCacheDir?.let { ComposeAttachmentStaging.inlineImagesDir(it) }
                    ?: File(System.getProperty("java.io.tmpdir"), ComposeAttachmentStaging.SUBDIR_INLINE_IMAGES).apply { mkdirs() }
            val resultBlocks = mutableListOf<ComposeBlock>()
            val newInlineAttachments = mutableListOf<OutgoingAttachment>()
            val newSizes = mutableMapOf<String, Long>()

            for (item in parsedBlocks) {
                when (item) {
                    is ParsedDraftBlock.Text -> {
                        resultBlocks.add(
                            ComposeBlock.Text(
                                value = TextFieldValue(item.markdown, TextRange(item.markdown.length)),
                            ),
                        )
                    }

                    is ParsedDraftBlock.InlineImage -> {
                        if (item.src.startsWith("data:image/", ignoreCase = true)) {
                            val staged =
                                ComposeInlineImageProcessor.stageDataUriImage(
                                    dataUri = item.src,
                                    suggestedFilename = item.filename,
                                    destDir = destDir,
                                )
                            if (staged != null) {
                                sessionStagedPaths.add(staged.file.absolutePath)
                                val att =
                                    OutgoingAttachment(
                                        path = staged.file.absolutePath,
                                        filename = staged.filename,
                                        mimeType = staged.mimeType,
                                        contentId = staged.contentId,
                                        isInline = true,
                                    )
                                newInlineAttachments.add(att)
                                newSizes[att.path] = staged.sizeBytes
                                resultBlocks.add(
                                    ComposeBlock.InlineImage(
                                        contentId = staged.contentId,
                                        path = staged.file.absolutePath,
                                        filename = staged.filename,
                                        mimeType = staged.mimeType,
                                        sizeBytes = staged.sizeBytes,
                                        displaySize = item.displaySize,
                                    ),
                                )
                            }
                        } else if (item.src.startsWith("cid:", ignoreCase = true)) {
                            val cid =
                                item.src
                                    .substring(4)
                                    .trim()
                                    .trimStart('<')
                                    .trimEnd('>')
                            val matched =
                                existingAttachments.firstOrNull {
                                    it.contentId
                                        ?.trim()
                                        ?.trimStart('<')
                                        ?.trimEnd('>')
                                        .equals(cid, ignoreCase = true)
                                }
                            if (matched != null) {
                                val size = resolveAttachmentSize(matched.path)
                                resultBlocks.add(
                                    ComposeBlock.InlineImage(
                                        contentId = cid,
                                        path = matched.path,
                                        filename = matched.filename,
                                        mimeType = matched.mimeType,
                                        sizeBytes = size,
                                        displaySize = item.displaySize,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            MaterializedDraftBlocks(
                blocks = normalizeComposeBlocks(resultBlocks),
                inlineAttachments = newInlineAttachments,
                inlineSizes = newSizes,
            )
        }

    fun stagePickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val sources =
            uris.map { uri ->
                object : PickedAttachmentSource {
                    override fun queryMetadata(): PickedAttachmentMetadata = attachmentUriReader.queryMetadata(uri)

                    override fun openInputStream(): InputStream? = attachmentUriReader.openInputStream(uri)
                }
            }
        stagePickedSources(sources)
    }

    internal fun stagePickedSources(sources: List<PickedAttachmentSource>) {
        if (sources.isEmpty()) return
        val status = _uiState.value.status
        if (status is ComposeStatus.Sending ||
            status is ComposeStatus.Sent ||
            status is ComposeStatus.Queued ||
            status is ComposeStatus.Discarded
        ) {
            return
        }

        val queuedEntries =
            sources.map { source ->
                val stagingId = UUID.randomUUID().toString()
                val destPathRef = AtomicReference<String?>(null)
                val placeholder =
                    StagingAttachment(
                        id = stagingId,
                        filename = "",
                        mimeType = "application/octet-stream",
                        bytesCopied = 0L,
                        totalBytes = null,
                    )
                val job =
                    viewModelScope.launch(start = CoroutineStart.LAZY) {
                        runAttachmentStagingTask(
                            stagingId = stagingId,
                            source = source,
                            destPathRef = destPathRef,
                        )
                    }
                Triple(stagingId, placeholder, ActiveStagingTask(job = job, destPath = destPathRef))
            }

        _uiState.update { state ->
            state.copy(
                stagingAttachments = state.stagingAttachments + queuedEntries.map { it.second },
                pendingForgottenAttachmentAction = null,
            )
        }

        for ((stagingId, _, task) in queuedEntries) {
            stagingTasks[stagingId] = task
        }
        for ((_, _, task) in queuedEntries) {
            task.job.start()
        }
    }

    fun cancelStagingAttachment(stagingId: String) {
        val task = stagingTasks.remove(stagingId)
        task?.job?.cancel()
        _stagingProgressBytes.update { current ->
            if (stagingId in current) current - stagingId else current
        }
        _uiState.update { state ->
            state.copy(
                stagingAttachments = state.stagingAttachments.filterNot { it.id == stagingId },
            )
        }
        val partialPath = task?.destPath?.get()
        if (partialPath != null) {
            sessionStagedPaths.remove(partialPath)
            operationScope.launch(ioDispatcher) {
                deletePartialStagingFiles(listOf(partialPath))
                syncActiveStagedPaths(_uiState.value.attachments)
            }
        }
    }

    fun cancelAllStagingAttachments() {
        val pathsToDelete = cancelAndCollectActiveStagingPaths()
        _stagingProgressBytes.update { current ->
            if (current.isEmpty()) current else emptyMap()
        }
        _uiState.update { state ->
            val hasPendingInline = state.blocks.any { it is ComposeBlock.PendingInlineImage }
            if (state.stagingAttachments.isEmpty() && !hasPendingInline) {
                state
            } else if (!hasPendingInline) {
                state.copy(stagingAttachments = emptyList())
            } else {
                val remainingBlocks =
                    normalizeComposeBlocks(
                        state.blocks.filterNot { it is ComposeBlock.PendingInlineImage },
                    )
                val nextActiveBlock = resolveActiveTextBlock(remainingBlocks, state.activeTextBlockId)
                state.copy(
                    stagingAttachments = emptyList(),
                    body = blocksToBodyText(remainingBlocks),
                    bodyValue = nextActiveBlock.value,
                    blocks = remainingBlocks,
                    activeTextBlockId = nextActiveBlock.id,
                )
            }
        }
        if (pathsToDelete.isNotEmpty()) {
            operationScope.launch(ioDispatcher) {
                deletePartialStagingFiles(pathsToDelete)
                syncActiveStagedPaths(_uiState.value.attachments)
            }
        }
    }

    private fun cancelAndCollectActiveStagingPaths(): List<String> {
        val paths = mutableListOf<String>()
        for (id in stagingTasks.keys.toList()) {
            val task = stagingTasks.remove(id) ?: continue
            task.job.cancel()
            task.destPath.get()?.let { path ->
                paths += path
                sessionStagedPaths.remove(path)
            }
        }
        for (id in inlinePhotoStagingTasks.keys.toList()) {
            val task = inlinePhotoStagingTasks.remove(id) ?: continue
            task.job.cancel()
            task.destPath.get()?.let { path ->
                paths += path
                sessionStagedPaths.remove(path)
            }
        }
        return paths
    }

    private fun deletePartialStagingFiles(paths: Collection<String>) {
        if (paths.isEmpty()) return
        if (attachmentCacheDir != null) {
            ComposeAttachmentStaging.deleteManagedFiles(paths, attachmentCacheDir)
        }
        for (path in paths) {
            runCatching {
                val file = File(path)
                if (file.isFile) {
                    file.delete()
                }
            }
        }
    }

    private suspend fun runAttachmentStagingTask(
        stagingId: String,
        source: PickedAttachmentSource,
        destPathRef: AtomicReference<String?>,
    ) {
        var filename = "attachment"
        var destFile: File? = null
        try {
            stagingSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val metadata =
                    withContext(ioDispatcher) {
                        source.queryMetadata()
                    }
                currentCoroutineContext().ensureActive()
                filename = sanitizeAttachmentFilename(metadata.filename)
                val mimeType = metadata.mimeType.ifBlank { "application/octet-stream" }
                val declaredSize = metadata.declaredSizeBytes?.takeIf { it >= 0L }

                _uiState.update { state ->
                    state.copy(
                        stagingAttachments =
                            state.stagingAttachments.map { item ->
                                if (item.id == stagingId) {
                                    item.copy(
                                        filename = filename,
                                        mimeType = mimeType,
                                        totalBytes = declaredSize,
                                    )
                                } else {
                                    item
                                }
                            },
                    )
                }

                val isCompressibleImage =
                    ComposeImageCompressor.isCompressibleImageAttachment(filename, mimeType)
                val stagingCeilingBytes =
                    if (isCompressibleImage) {
                        MAX_COMPRESSIBLE_IMAGE_STAGING_BYTES
                    } else {
                        MAX_COMPOSE_ATTACHMENT_BYTES
                    }

                if (declaredSize != null &&
                    (
                        declaredSize > stagingCeilingBytes ||
                            (!isCompressibleImage && _uiState.value.totalAttachmentBytes + declaredSize > MAX_COMPOSE_ATTACHMENT_BYTES)
                    )
                ) {
                    finishStagingTask(stagingId)
                    addAttachments(
                        newAttachments = emptyList(),
                        oversizedFilenames = listOf(filename),
                    )
                    return
                }

                val stagingRoot =
                    attachmentCacheDir
                        ?: File(System.getProperty("java.io.tmpdir"), ComposeAttachmentStaging.DIR_COMPOSE_STAGING)
                val dest =
                    withContext(ioDispatcher) {
                        val dir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                        File(dir, "${UUID.randomUUID()}_$filename")
                    }
                destFile = dest
                destPathRef.set(dest.absolutePath)
                syncActiveStagedPaths(_uiState.value.attachments)

                val copiedBytes =
                    withContext(ioDispatcher) {
                        val stream = source.openInputStream() ?: return@withContext null
                        var total = 0L
                        var lastEmittedBytes = 0L
                        var lastEmitMs = monotonicClockMs()
                        stream.use { input ->
                            dest.outputStream().use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    ensureActive()
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    total += read
                                    if (total > stagingCeilingBytes ||
                                        (!isCompressibleImage && _uiState.value.totalAttachmentBytes + total > MAX_COMPOSE_ATTACHMENT_BYTES)
                                    ) {
                                        throw AttachmentTooLargeException()
                                    }
                                    output.write(buffer, 0, read)
                                    val nowMs = monotonicClockMs()
                                    if (nowMs - lastEmitMs >= STAGING_PROGRESS_THROTTLE_MS && total > lastEmittedBytes) {
                                        lastEmitMs = nowMs
                                        lastEmittedBytes = total
                                        updateStagingProgress(stagingId, total)
                                    }
                                }
                            }
                        }
                        total
                    }

                currentCoroutineContext().ensureActive()

                if (copiedBytes == null) {
                    cleanupFailedStagingFile(stagingId, dest)
                    addAttachments(
                        newAttachments = emptyList(),
                        unreadableFilenames = listOf(filename),
                    )
                    return
                }

                finishStagingTask(stagingId)
                addAttachments(
                    newAttachments =
                        listOf(
                            OutgoingAttachment(
                                path = dest.absolutePath,
                                filename = filename,
                                mimeType = mimeType,
                            ),
                        ),
                    knownSizes = mapOf(dest.absolutePath to copiedBytes),
                )
            }
        } catch (cancelled: CancellationException) {
            cleanupFailedStagingFile(stagingId, destFile)
            throw cancelled
        } catch (_: AttachmentTooLargeException) {
            cleanupFailedStagingFile(stagingId, destFile)
            addAttachments(
                newAttachments = emptyList(),
                oversizedFilenames = listOf(filename),
            )
        } catch (_: Exception) {
            cleanupFailedStagingFile(stagingId, destFile)
            addAttachments(
                newAttachments = emptyList(),
                unreadableFilenames = listOf(filename),
            )
        }
    }

    private fun updateStagingProgress(
        stagingId: String,
        bytesCopied: Long,
    ) {
        if (!stagingTasks.containsKey(stagingId)) return
        _stagingProgressBytes.update { current ->
            if (current[stagingId] == bytesCopied) {
                current
            } else {
                current + (stagingId to bytesCopied)
            }
        }
    }

    private fun finishStagingTask(stagingId: String) {
        stagingTasks.remove(stagingId)
        _stagingProgressBytes.update { current ->
            if (stagingId in current) current - stagingId else current
        }
        _uiState.update { state ->
            if (state.stagingAttachments.none { it.id == stagingId }) {
                state
            } else {
                state.copy(
                    stagingAttachments = state.stagingAttachments.filterNot { it.id == stagingId },
                )
            }
        }
    }

    private suspend fun cleanupFailedStagingFile(
        stagingId: String,
        destFile: File?,
    ) {
        finishStagingTask(stagingId)
        val path = destFile?.absolutePath ?: return
        sessionStagedPaths.remove(path)
        withContext(NonCancellable + ioDispatcher) {
            deletePartialStagingFiles(listOf(path))
            syncActiveStagedPaths(_uiState.value.attachments)
        }
    }

    fun addAttachments(
        newAttachments: List<OutgoingAttachment>,
        knownSizes: Map<String, Long> = emptyMap(),
        oversizedFilenames: List<String> = emptyList(),
        unreadableFilenames: List<String> = emptyList(),
    ) {
        if (newAttachments.isEmpty() && oversizedFilenames.isEmpty() && unreadableFilenames.isEmpty()) return

        val existingPaths =
            _uiState.value.attachments
                .map { it.path }
                .toSet()
        val deduped = newAttachments.filterNot { it.path in existingPaths }
        val needsDiskSizeRead = deduped.any { it.path !in knownSizes }
        if (!needsDiskSizeRead) {
            applyAddedAttachments(
                newAttachments = newAttachments,
                resolvedSizes = knownSizes,
                oversizedFilenames = oversizedFilenames,
                unreadableFilenames = unreadableFilenames,
            )
            return
        }

        viewModelScope.launch {
            val resolvedSizes =
                withContext(ioDispatcher) {
                    resolveAttachmentSizes(deduped, knownSizes)
                }
            applyAddedAttachments(
                newAttachments = newAttachments,
                resolvedSizes = resolvedSizes,
                oversizedFilenames = oversizedFilenames,
                unreadableFilenames = unreadableFilenames,
            )
        }
    }

    private fun applyAddedAttachments(
        newAttachments: List<OutgoingAttachment>,
        resolvedSizes: Map<String, Long>,
        oversizedFilenames: List<String>,
        unreadableFilenames: List<String>,
    ) {
        val currentState = _uiState.value
        val existingPaths = currentState.attachments.map { it.path }.toSet()
        val deduped = newAttachments.filterNot { it.path in existingPaths }

        var runningTotal = currentState.totalAttachmentBytes
        val accepted = mutableListOf<OutgoingAttachment>()
        val acceptedSizes = mutableMapOf<String, Long>()
        val rejectedOversized = oversizedFilenames.toMutableList()
        val rejectedPathsToDelete = mutableListOf<String>()
        val newlyHeldOverLimitImages = mutableListOf<PendingOverLimitImage>()

        for (attachment in deduped) {
            val sizeBytes = resolvedSizes[attachment.path]?.coerceAtLeast(0L) ?: 0L
            val isCompressible =
                !attachment.isInline &&
                    ComposeImageCompressor.isCompressibleImageAttachment(attachment.filename, attachment.mimeType)
            val exceedsLimit =
                sizeBytes > MAX_COMPOSE_ATTACHMENT_BYTES || runningTotal + sizeBytes > MAX_COMPOSE_ATTACHMENT_BYTES
            if (exceedsLimit) {
                if (isCompressible) {
                    val held = PendingOverLimitImage(attachment = attachment, sizeBytes = sizeBytes)
                    pendingOverLimitImages[attachment.path] = held
                    newlyHeldOverLimitImages += held
                    registerCompressibleImageRecord(attachment, sizeBytes)
                } else {
                    rejectedOversized += attachment.filename
                    rejectedPathsToDelete += attachment.path
                }
            } else {
                runningTotal += sizeBytes
                accepted += attachment
                acceptedSizes[attachment.path] = sizeBytes
                if (isCompressible) {
                    registerCompressibleImageRecord(attachment, sizeBytes)
                }
            }
        }

        if (rejectedPathsToDelete.isNotEmpty()) {
            operationScope.launch(ioDispatcher) {
                rejectedPathsToDelete.forEach { path ->
                    runCatching { File(path).delete() }
                }
            }
        }

        val errorInfo =
            buildAttachmentError(
                rejectedOversized = rejectedOversized,
                unreadableFilenames = unreadableFilenames,
            )

        if (accepted.isEmpty() && errorInfo == null && newlyHeldOverLimitImages.isEmpty()) return

        _uiState.update { state ->
            val updatedAttachments = if (accepted.isNotEmpty()) state.attachments + accepted else state.attachments
            val updatedSizes = if (acceptedSizes.isNotEmpty()) state.attachmentSizes + acceptedSizes else state.attachmentSizes
            val clearPreviousError = errorInfo == null && accepted.isNotEmpty()
            state.copy(
                attachments = updatedAttachments,
                attachmentSizes = updatedSizes,
                missingAttachmentNames = if (accepted.isNotEmpty()) emptyList() else state.missingAttachmentNames,
                hasUnsavedChanges = state.hasUnsavedChanges || accepted.isNotEmpty(),
                draftSaveStatus =
                    if (accepted.isNotEmpty()) {
                        clearedDraftSaveStatus(state.draftSaveStatus)
                    } else {
                        state.draftSaveStatus
                    },
                error =
                    when {
                        errorInfo != null -> errorInfo.message
                        clearPreviousError -> null
                        else -> state.error
                    },
                errorResId =
                    when {
                        errorInfo != null -> errorInfo.resId
                        clearPreviousError -> null
                        else -> state.errorResId
                    },
                errorArg =
                    when {
                        errorInfo != null -> errorInfo.arg
                        clearPreviousError -> null
                        else -> state.errorArg
                    },
            )
        }
        if (accepted.isNotEmpty()) {
            onDraftContentMutated()
            val updatedState = _uiState.value
            viewModelScope.launch {
                syncActiveStagedPaths(updatedState.attachments)
            }
            val activePreset = updatedState.imageSizePreset
            if (activePreset != ComposeImageSizePreset.ACTUAL &&
                newlyHeldOverLimitImages.isEmpty() &&
                accepted.any { !it.isInline && ComposeImageCompressor.isCompressibleImageAttachment(it.filename, it.mimeType) }
            ) {
                selectImageSizePreset(activePreset)
            }
        }
        if (newlyHeldOverLimitImages.isNotEmpty()) {
            viewModelScope.launch {
                syncActiveStagedPaths(_uiState.value.attachments)
            }
            evaluateOverLimitRecovery()
        }
    }

    fun openImageSizeSheet() {
        val state = _uiState.value
        val compressibleAttachments =
            state.regularAttachments.filter {
                ComposeImageCompressor.isCompressibleImageAttachment(it.filename, it.mimeType)
            }
        val pendingList = pendingOverLimitImages.values.toList()
        if (compressibleAttachments.isEmpty() && pendingList.isEmpty()) return

        val records = collectCompressibleRecords(compressibleAttachments, state.attachmentSizes, pendingList)
        val nonCompressibleBytes = computeNonCompressibleBytes(state)
        val isRecovery = pendingList.isNotEmpty()
        val initialOptions =
            buildInitialImageSizeOptions(
                records = records,
                nonCompressibleBytes = nonCompressibleBytes,
            )
        val currentRecommended =
            if (isRecovery) {
                findLargestFittingCompressedPreset(initialOptions)
            } else {
                null
            }
        val selectedPreset =
            if (isRecovery && currentRecommended != null) {
                currentRecommended
            } else {
                state.imageSizePreset
            }

        _uiState.update {
            it.copy(
                imageSizeSheetState =
                    ComposeImageSizeSheetState(
                        photoCount = records.size,
                        selectedPreset = selectedPreset,
                        recommendedPreset = currentRecommended,
                        options = initialOptions,
                        isOverLimitRecovery = isRecovery,
                        isComputing = initialOptions.any { opt -> opt.isEstimated },
                    ),
            )
        }

        imageSizeComputationJob?.cancel()
        imageSizeComputationJob =
            viewModelScope.launch {
                val exactOptions =
                    withContext(ioDispatcher) {
                        computeExactImageSizeOptions(
                            records = records,
                            nonCompressibleBytes = nonCompressibleBytes,
                        )
                    }
                syncActiveStagedPaths(_uiState.value.attachments)
                val recommended =
                    if (isRecovery) {
                        findLargestFittingCompressedPreset(exactOptions)
                    } else {
                        null
                    }
                _uiState.update { current ->
                    val sheet = current.imageSizeSheetState ?: return@update current
                    current.copy(
                        imageSizeSheetState =
                            sheet.copy(
                                selectedPreset = if (isRecovery && recommended != null) recommended else sheet.selectedPreset,
                                recommendedPreset = recommended,
                                options = exactOptions,
                                isComputing = false,
                            ),
                    )
                }
            }
    }

    fun selectImageSizePreset(preset: ComposeImageSizePreset) {
        val state = _uiState.value
        val compressibleAttachments =
            state.regularAttachments.filter {
                ComposeImageCompressor.isCompressibleImageAttachment(it.filename, it.mimeType)
            }
        val pendingSnapshot = pendingOverLimitImages.values.toList()
        if (compressibleAttachments.isEmpty() && pendingSnapshot.isEmpty()) {
            _uiState.update { it.copy(imageSizeSheetState = null) }
            return
        }

        imageSizeComputationJob?.cancel()
        imageSizeApplyJob?.cancel()

        val records = collectCompressibleRecords(compressibleAttachments, state.attachmentSizes, pendingSnapshot)
        _uiState.update {
            it.copy(
                imageSizeSheetState = null,
                isApplyingImageSizePreset = true,
            )
        }

        imageSizeApplyJob =
            viewModelScope.launch {
                val resolvedByOriginalPath =
                    withContext(ioDispatcher) {
                        records.associate { record ->
                            record.originalAttachment.path to getOrCreateVariant(record, preset)
                        }
                    }

                val latestState = _uiState.value
                val updatedAttachments = mutableListOf<OutgoingAttachment>()
                val updatedSizes = mutableMapOf<String, Long>()
                val includedOriginalPaths = HashSet<String>()

                for (att in latestState.attachments) {
                    if (!att.isInline && ComposeImageCompressor.isCompressibleImageAttachment(att.filename, att.mimeType)) {
                        val originalPath = variantPathToOriginalPath[att.path] ?: att.path
                        val variant = resolvedByOriginalPath[originalPath]
                        if (variant != null) {
                            updatedAttachments += variant.attachment
                            updatedSizes[variant.attachment.path] = variant.sizeBytes
                            includedOriginalPaths += originalPath
                        } else {
                            updatedAttachments += att
                            latestState.attachmentSizes[att.path]?.let { updatedSizes[att.path] = it }
                        }
                    } else {
                        updatedAttachments += att
                        latestState.attachmentSizes[att.path]?.let { updatedSizes[att.path] = it }
                    }
                }

                for (pending in pendingSnapshot) {
                    val originalPath = pending.attachment.path
                    if (originalPath in includedOriginalPaths) continue
                    val variant = resolvedByOriginalPath[originalPath]
                    if (variant != null) {
                        updatedAttachments += variant.attachment
                        updatedSizes[variant.attachment.path] = variant.sizeBytes
                        includedOriginalPaths += originalPath
                    }
                }

                val newTotalBytes = updatedAttachments.sumOf { updatedSizes[it.path] ?: 0L }
                if (newTotalBytes > MAX_COMPOSE_ATTACHMENT_BYTES) {
                    _uiState.update { it.copy(isApplyingImageSizePreset = false) }
                    if (pendingOverLimitImages.isNotEmpty()) {
                        evaluateOverLimitRecovery()
                    }
                    return@launch
                }

                for (pending in pendingSnapshot) {
                    pendingOverLimitImages.remove(pending.attachment.path)
                }

                _uiState.update { current ->
                    val clearLimitError = current.errorResId in ATTACHMENT_LIMIT_ERROR_RES_IDS
                    current.copy(
                        attachments = updatedAttachments,
                        attachmentSizes = updatedSizes,
                        imageSizePreset = preset,
                        imageSizeSheetState = null,
                        isApplyingImageSizePreset = false,
                        hasUnsavedChanges = true,
                        draftSaveStatus = clearedDraftSaveStatus(current.draftSaveStatus),
                        error = if (clearLimitError) null else current.error,
                        errorResId = if (clearLimitError) null else current.errorResId,
                        errorArg = if (clearLimitError) null else current.errorArg,
                    )
                }
                syncActiveStagedPaths(updatedAttachments)
                onDraftContentMutated()
            }
    }

    fun dismissImageSizeSheet() {
        imageSizeComputationJob?.cancel()
        val hadPending = pendingOverLimitImages.isNotEmpty()
        val discardedPaths = mutableListOf<String>()
        if (hadPending) {
            val snapshot = pendingOverLimitImages.values.toList()
            pendingOverLimitImages.clear()
            for (pending in snapshot) {
                val originalPath = pending.attachment.path
                discardedPaths += originalPath
                val record = compressibleImageRecords.remove(originalPath)
                record?.variants?.values?.forEach { variant ->
                    variantPathToOriginalPath.remove(variant.attachment.path)
                    if (variant.attachment.path != originalPath) {
                        discardedPaths += variant.attachment.path
                        resizedVariantPaths.remove(variant.attachment.path)
                    }
                }
                sessionStagedPaths.remove(originalPath)
            }
        }
        _uiState.update { it.copy(imageSizeSheetState = null) }
        if (discardedPaths.isNotEmpty()) {
            viewModelScope.launch(NonCancellable + ioDispatcher) {
                deletePartialStagingFiles(discardedPaths)
                syncActiveStagedPaths(_uiState.value.attachments)
            }
        }
    }

    private fun evaluateOverLimitRecovery() {
        val state = _uiState.value
        val compressibleAttachments =
            state.regularAttachments.filter {
                ComposeImageCompressor.isCompressibleImageAttachment(it.filename, it.mimeType)
            }
        val pendingSnapshot = pendingOverLimitImages.values.toList()
        if (pendingSnapshot.isEmpty()) return

        val records = collectCompressibleRecords(compressibleAttachments, state.attachmentSizes, pendingSnapshot)
        val nonCompressibleBytes = computeNonCompressibleBytes(state)
        val initialOptions =
            buildInitialImageSizeOptions(
                records = records,
                nonCompressibleBytes = nonCompressibleBytes,
            )
        val initialRecommended = findLargestFittingCompressedPreset(initialOptions)
        val initialSelected = initialRecommended ?: ComposeImageSizePreset.SMALL

        _uiState.update { current ->
            current.copy(
                imageSizeSheetState =
                    ComposeImageSizeSheetState(
                        photoCount = records.size,
                        selectedPreset = initialSelected,
                        recommendedPreset = initialRecommended,
                        options = initialOptions,
                        isOverLimitRecovery = true,
                        isComputing = true,
                    ),
            )
        }

        imageSizeComputationJob?.cancel()
        imageSizeComputationJob =
            viewModelScope.launch {
                val exactOptions =
                    withContext(ioDispatcher) {
                        computeExactImageSizeOptions(
                            records = records,
                            nonCompressibleBytes = nonCompressibleBytes,
                        )
                    }
                syncActiveStagedPaths(_uiState.value.attachments)

                val recommended = findLargestFittingCompressedPreset(exactOptions)
                if (recommended == null) {
                    val oversizedNames = pendingSnapshot.map { it.attachment.filename }
                    val pathsToDelete = mutableListOf<String>()
                    for (pending in pendingSnapshot) {
                        val originalPath = pending.attachment.path
                        pendingOverLimitImages.remove(originalPath)
                        pathsToDelete += originalPath
                        val record = compressibleImageRecords.remove(originalPath)
                        record?.variants?.values?.forEach { variant ->
                            variantPathToOriginalPath.remove(variant.attachment.path)
                            if (variant.attachment.path != originalPath) {
                                pathsToDelete += variant.attachment.path
                                resizedVariantPaths.remove(variant.attachment.path)
                            }
                        }
                        sessionStagedPaths.remove(originalPath)
                    }
                    if (pathsToDelete.isNotEmpty()) {
                        withContext(NonCancellable + ioDispatcher) {
                            deletePartialStagingFiles(pathsToDelete)
                            syncActiveStagedPaths(_uiState.value.attachments)
                        }
                    }
                    val errorInfo =
                        buildAttachmentError(
                            rejectedOversized = oversizedNames,
                            unreadableFilenames = emptyList(),
                        )
                    _uiState.update { current ->
                        current.copy(
                            imageSizeSheetState = null,
                            error = errorInfo?.message ?: current.error,
                            errorResId = errorInfo?.resId ?: current.errorResId,
                            errorArg = errorInfo?.arg ?: current.errorArg,
                        )
                    }
                    return@launch
                }

                _uiState.update { current ->
                    val sheet = current.imageSizeSheetState ?: return@update current
                    current.copy(
                        imageSizeSheetState =
                            sheet.copy(
                                photoCount = records.size,
                                selectedPreset = recommended,
                                recommendedPreset = recommended,
                                options = exactOptions,
                                isOverLimitRecovery = true,
                                isComputing = false,
                            ),
                    )
                }
            }
    }

    private fun registerCompressibleImageRecord(
        attachment: OutgoingAttachment,
        sizeBytes: Long,
    ): CompressibleImageRecord {
        val existingOriginalPath = variantPathToOriginalPath[attachment.path]
        if (existingOriginalPath != null) {
            compressibleImageRecords[existingOriginalPath]?.let { return it }
        }
        return compressibleImageRecords.computeIfAbsent(attachment.path) {
            variantPathToOriginalPath[attachment.path] = attachment.path
            CompressibleImageRecord(
                originalAttachment = attachment,
                originalSizeBytes = sizeBytes.coerceAtLeast(0L),
            )
        }
    }

    private fun collectCompressibleRecords(
        compressibleAttachments: List<OutgoingAttachment>,
        attachmentSizes: Map<String, Long>,
        pendingImages: List<PendingOverLimitImage>,
        allowDiskSizeProbe: Boolean = false,
    ): List<CompressibleImageRecord> {
        val result = ArrayList<CompressibleImageRecord>(compressibleAttachments.size + pendingImages.size)
        val seen = HashSet<String>()
        for (att in compressibleAttachments) {
            val size =
                attachmentSizes[att.path]
                    ?: if (allowDiskSizeProbe) resolveAttachmentSize(att.path) else 0L
            val record = registerCompressibleImageRecord(att, size)
            if (seen.add(record.originalAttachment.path)) {
                result += record
            }
        }
        for (pending in pendingImages) {
            val record = registerCompressibleImageRecord(pending.attachment, pending.sizeBytes)
            if (seen.add(record.originalAttachment.path)) {
                result += record
            }
        }
        return result
    }

    private fun computeNonCompressibleBytes(state: ComposeUiState): Long =
        state.attachments
            .filter { att ->
                att.isInline || !ComposeImageCompressor.isCompressibleImageAttachment(att.filename, att.mimeType)
            }.sumOf { state.attachmentSizes[it.path] ?: 0L }

    private fun buildInitialImageSizeOptions(
        records: List<CompressibleImageRecord>,
        nonCompressibleBytes: Long,
    ): List<ComposeImageSizeOption> =
        ComposeImageSizePreset.entries.map { preset ->
            if (preset == ComposeImageSizePreset.ACTUAL) {
                val total = nonCompressibleBytes + records.sumOf { it.originalSizeBytes }
                ComposeImageSizeOption(
                    preset = preset,
                    totalAttachmentBytes = total,
                    isOverLimit = total > MAX_COMPOSE_ATTACHMENT_BYTES,
                    isEstimated = false,
                )
            } else {
                var allCached = true
                var imagesTotal = 0L
                for (record in records) {
                    val cached = record.variants[preset]
                    if (cached != null) {
                        imagesTotal += cached.sizeBytes
                    } else {
                        allCached = false
                        imagesTotal +=
                            ComposeImageCompressor.estimateCompressedSizeBytesInMemory(
                                originalSizeBytes = record.originalSizeBytes,
                                preset = preset,
                                cachedWidth = record.cachedWidth,
                                cachedHeight = record.cachedHeight,
                            )
                    }
                }
                val total = nonCompressibleBytes + imagesTotal
                ComposeImageSizeOption(
                    preset = preset,
                    totalAttachmentBytes = total,
                    isOverLimit = total > MAX_COMPOSE_ATTACHMENT_BYTES,
                    isEstimated = !allCached,
                )
            }
        }

    private suspend fun computeExactImageSizeOptions(
        records: List<CompressibleImageRecord>,
        nonCompressibleBytes: Long,
    ): List<ComposeImageSizeOption> =
        coroutineScope {
            val perPhotoVariants =
                records
                    .map { record ->
                        async(ioDispatcher) {
                            imageCompressionSemaphore.withPermit {
                                currentCoroutineContext().ensureActive()
                                getOrCreateAllCompressedVariants(record)
                            }
                        }
                    }.awaitAll()

            ComposeImageSizePreset.entries.map { preset ->
                currentCoroutineContext().ensureActive()
                val imagesTotal =
                    if (preset == ComposeImageSizePreset.ACTUAL) {
                        records.sumOf { it.originalSizeBytes }
                    } else {
                        perPhotoVariants.sumOf { variants ->
                            variants[preset]?.sizeBytes ?: 0L
                        }
                    }
                val total = nonCompressibleBytes + imagesTotal
                ComposeImageSizeOption(
                    preset = preset,
                    totalAttachmentBytes = total,
                    isOverLimit = total > MAX_COMPOSE_ATTACHMENT_BYTES,
                    isEstimated = false,
                )
            }
        }

    private fun findLargestFittingCompressedPreset(options: List<ComposeImageSizeOption>): ComposeImageSizePreset? =
        ComposeImageSizePreset.COMPRESSED_PRESETS.firstOrNull { preset ->
            val opt = options.firstOrNull { it.preset == preset }
            opt != null && !opt.isOverLimit
        }

    private suspend fun getOrCreateAllCompressedVariants(
        record: CompressibleImageRecord,
    ): Map<ComposeImageSizePreset, VariantFile> {
        ensureOriginalSizeResolvedOnIo(record)
        val resolved = LinkedHashMap<ComposeImageSizePreset, VariantFile>(ComposeImageSizePreset.COMPRESSED_PRESETS.size)
        val missingPresets = ArrayList<ComposeImageSizePreset>(ComposeImageSizePreset.COMPRESSED_PRESETS.size)
        for (preset in ComposeImageSizePreset.COMPRESSED_PRESETS) {
            val cached = record.variants[preset]
            if (cached != null && File(cached.attachment.path).isFile) {
                resolved[preset] = cached
            } else {
                missingPresets += preset
            }
        }
        if (missingPresets.isEmpty()) {
            return resolved
        }

        val stagingRoot =
            attachmentCacheDir
                ?: File(System.getProperty("java.io.tmpdir"), ComposeAttachmentStaging.DIR_COMPOSE_STAGING)
        val destDir = ComposeAttachmentStaging.resizedImagesDir(stagingRoot)
        val coroutineContext = currentCoroutineContext()
        val batchResult =
            ComposeImageCompressor.compressImageAttachmentPresets(
                sourceFile = File(record.originalAttachment.path),
                originalFilename = record.originalAttachment.filename,
                originalMimeType = record.originalAttachment.mimeType,
                originalSizeBytes = record.originalSizeBytes,
                presets = missingPresets,
                destDir = destDir,
                checkCancelled = { coroutineContext.ensureActive() },
            )
        if (batchResult.orientedWidth != null && batchResult.orientedHeight != null) {
            record.cachedWidth = batchResult.orientedWidth
            record.cachedHeight = batchResult.orientedHeight
        }
        for (preset in missingPresets) {
            val result = batchResult.results[preset] ?: continue
            resolved[preset] = registerCompressedVariant(record, preset, result)
        }
        return resolved
    }

    private suspend fun getOrCreateVariant(
        record: CompressibleImageRecord,
        preset: ComposeImageSizePreset,
    ): VariantFile {
        ensureOriginalSizeResolvedOnIo(record)
        if (preset == ComposeImageSizePreset.ACTUAL) {
            return VariantFile(record.originalAttachment, record.originalSizeBytes)
        }
        val cached = record.variants[preset]
        if (cached != null && File(cached.attachment.path).isFile) {
            return cached
        }
        val stagingRoot =
            attachmentCacheDir
                ?: File(System.getProperty("java.io.tmpdir"), ComposeAttachmentStaging.DIR_COMPOSE_STAGING)
        val destDir = ComposeAttachmentStaging.resizedImagesDir(stagingRoot)
        val coroutineContext = currentCoroutineContext()
        val batchResult =
            ComposeImageCompressor.compressImageAttachmentPresets(
                sourceFile = File(record.originalAttachment.path),
                originalFilename = record.originalAttachment.filename,
                originalMimeType = record.originalAttachment.mimeType,
                originalSizeBytes = record.originalSizeBytes,
                presets = listOf(preset),
                destDir = destDir,
                checkCancelled = { coroutineContext.ensureActive() },
            )
        if (batchResult.orientedWidth != null && batchResult.orientedHeight != null) {
            record.cachedWidth = batchResult.orientedWidth
            record.cachedHeight = batchResult.orientedHeight
        }
        val result =
            batchResult.results[preset]
                ?: return VariantFile(record.originalAttachment, record.originalSizeBytes)
        return registerCompressedVariant(record, preset, result)
    }

    private fun ensureOriginalSizeResolvedOnIo(record: CompressibleImageRecord) {
        if (record.originalSizeBytes <= 0L) {
            val resolvedSize = resolveAttachmentSize(record.originalAttachment.path)
            if (resolvedSize > 0L) {
                record.originalSizeBytes = resolvedSize
                record.variants[ComposeImageSizePreset.ACTUAL] =
                    VariantFile(record.originalAttachment, resolvedSize)
            }
        }
    }

    private fun registerCompressedVariant(
        record: CompressibleImageRecord,
        preset: ComposeImageSizePreset,
        result: ComposeImageCompressor.CompressedImageResult,
    ): VariantFile {
        val variantAttachment =
            OutgoingAttachment(
                path = result.file.absolutePath,
                filename = result.filename,
                mimeType = result.mimeType,
                contentId = record.originalAttachment.contentId,
                isInline = false,
            )
        val variant = VariantFile(attachment = variantAttachment, sizeBytes = result.sizeBytes)
        record.variants[preset] = variant
        variantPathToOriginalPath[variantAttachment.path] = record.originalAttachment.path
        if (result.wasReencoded && variantAttachment.path != record.originalAttachment.path) {
            resizedVariantPaths += variantAttachment.path
            sessionStagedPaths += variantAttachment.path
        }
        return variant
    }

    private fun collectUnusedImageSizePaths(activeAttachments: List<OutgoingAttachment>): List<String> {
        val activePaths = activeAttachments.map { it.path }.toSet()
        val toDelete = LinkedHashSet<String>()
        for (pending in pendingOverLimitImages.values) {
            if (pending.attachment.path !in activePaths) {
                toDelete += pending.attachment.path
            }
        }
        for (record in compressibleImageRecords.values) {
            if (record.originalAttachment.path !in activePaths &&
                ComposeAttachmentStaging.isManagedPath(record.originalAttachment.path, attachmentCacheDir)
            ) {
                toDelete += record.originalAttachment.path
            }
            for (variant in record.variants.values) {
                if (variant.attachment.path != record.originalAttachment.path &&
                    variant.attachment.path !in activePaths
                ) {
                    toDelete += variant.attachment.path
                }
            }
        }
        for (resizedPath in resizedVariantPaths) {
            if (resizedPath !in activePaths) {
                toDelete += resizedPath
            }
        }
        pendingOverLimitImages.clear()
        compressibleImageRecords.clear()
        variantPathToOriginalPath.clear()
        resizedVariantPaths.clear()
        return toDelete.toList()
    }

    fun removeAttachment(path: String) {
        var removedSnapshot: ComposeUndoAction.RemovedAttachment? = null
        _uiState.update { state ->
            val index = state.attachments.indexOfFirst { it.path == path }
            if (index < 0) return@update state

            val removedAttachment = state.attachments[index]
            val removedSize = state.attachmentSizes[path]
            val undo =
                ComposeUndoAction.RemovedAttachment(
                    id = ++nextUndoId,
                    attachment = removedAttachment,
                    sizeBytes = removedSize,
                    index = index,
                )
            removedSnapshot = undo
            val updatedAttachments = state.attachments.toMutableList().apply { removeAt(index) }
            val updatedSizes = state.attachmentSizes - path
            val updatedTotal = updatedAttachments.sumOf { updatedSizes[it.path] ?: 0L }
            val clearLimitError =
                updatedTotal <= MAX_COMPOSE_ATTACHMENT_BYTES &&
                    state.errorResId in ATTACHMENT_LIMIT_ERROR_RES_IDS
            state.copy(
                attachments = updatedAttachments,
                attachmentSizes = updatedSizes,
                pendingUndo = undo,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                error = if (clearLimitError) null else state.error,
                errorResId = if (clearLimitError) null else state.errorResId,
                errorArg = if (clearLimitError) null else state.errorArg,
            )
        }
        if (removedSnapshot == null) return
        val updatedAttachments = _uiState.value.attachments
        viewModelScope.launch {
            syncActiveStagedPaths(updatedAttachments)
        }
        onDraftContentMutated()
    }

    fun clearError() {
        _uiState.update { it.copy(error = null, errorResId = null, errorArg = null) }
    }

    fun dismissMissingAttachmentsGuard() {
        val current = _uiState.value
        if (!current.isAutosaveBlockedByMissingAttachments) return
        val clearMissingError = current.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
        val updated =
            current.copy(
                missingAttachmentNames = emptyList(),
                error = if (clearMissingError) null else current.error,
                errorResId = if (clearMissingError) null else current.errorResId,
                errorArg = if (clearMissingError) null else current.errorArg,
            )
        _uiState.value = updated
        persistState(updated)
        if (isInitialized && updated.hasUnsavedChanges) {
            scheduleAutosave()
        }
    }

    fun retryDraftAttachmentExtraction() {
        val current = _uiState.value
        val draftEmailId = current.draftEmailId ?: return
        if (current.mode != ComposeMode.EDIT_DRAFT ||
            !current.isAutosaveBlockedByMissingAttachments ||
            current.isRetryingAttachments ||
            current.isLoading ||
            current.isSubmitting
        ) {
            return
        }
        _uiState.update { it.copy(isRetryingAttachments = true) }
        viewModelScope.launch {
            val draftBody = runSuspendCatching { mailRepository.body(draftEmailId) }.getOrNull()
            if (draftBody == null) {
                _uiState.update { state ->
                    val failedCount = state.missingAttachmentNames.size.coerceAtLeast(1)
                    val info = buildDraftAttachmentLoadError(failedCount)
                    state.copy(
                        isRetryingAttachments = false,
                        error = info.message,
                        errorResId = info.resId,
                        errorArg = info.arg,
                    )
                }
                return@launch
            }

            val currentAttachments = _uiState.value.attachments
            val presentAttachments =
                withContext(ioDispatcher) {
                    currentAttachments.filter { isAttachmentFilePresent(it.path) }
                }
            val remainingPresent = presentAttachments.toMutableList()
            val toExtract = mutableListOf<Attachment>()
            for (serverAttachment in draftBody.attachments) {
                val matchIdx =
                    remainingPresent
                        .indexOfFirst {
                            it.filename == serverAttachment.filename &&
                                it.mimeType.equals(serverAttachment.mimeType, ignoreCase = true)
                        }.takeIf { it >= 0 }
                        ?: remainingPresent.indexOfFirst { it.filename == serverAttachment.filename }
                if (matchIdx >= 0) {
                    remainingPresent.removeAt(matchIdx)
                } else {
                    toExtract += serverAttachment
                }
            }

            val extracted =
                if (toExtract.isNotEmpty()) {
                    extractAttachmentsToCache(
                        emailId = draftEmailId,
                        attachments = toExtract,
                        cacheSubdir = ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS,
                    )
                } else {
                    ExtractedAttachmentsResult(emptyList(), 0)
                }

            val latest = _uiState.value
            val latestPresent =
                withContext(ioDispatcher) {
                    latest.attachments.filter { isAttachmentFilePresent(it.path) }
                }
            val mergedAttachments = (latestPresent + extracted.attachments).distinctBy { it.path }
            val mergedSizes = resolveAttachmentSizesOnIo(mergedAttachments, latest.attachmentSizes + extracted.knownSizes)
            val remainingMissing =
                if (extracted.failedCount > 0) {
                    extracted.failedFilenames
                        .filter { it.isNotBlank() }
                        .distinct()
                        .ifEmpty { List(extracted.failedCount) { "attachment-${it + 1}" } }
                } else {
                    emptyList()
                }
            val retryError =
                if (extracted.failedCount > 0) {
                    buildDraftAttachmentLoadError(extracted.failedCount)
                } else {
                    null
                }
            val clearMissingError = retryError == null && latest.errorResId in MISSING_ATTACHMENT_ERROR_RES_IDS
            val updated =
                latest.copy(
                    attachments = mergedAttachments,
                    attachmentSizes = mergedSizes,
                    missingAttachmentNames = remainingMissing,
                    isRetryingAttachments = false,
                    error =
                        when {
                            retryError != null -> retryError.message
                            clearMissingError -> null
                            else -> latest.error
                        },
                    errorResId =
                        when {
                            retryError != null -> retryError.resId
                            clearMissingError -> null
                            else -> latest.errorResId
                        },
                    errorArg =
                        when {
                            retryError != null -> retryError.arg
                            clearMissingError -> null
                            else -> latest.errorArg
                        },
                )
            _uiState.value = updated
            syncActiveStagedPaths(updated.attachments)
            persistState(updated)
            if (remainingMissing.isEmpty() && isInitialized && updated.hasUnsavedChanges) {
                scheduleAutosave()
            }
        }
    }

    fun retryForwardSourceAttachment() {
        val current = _uiState.value
        val refEmailId = initialParams.replyToEmailId ?: return
        if (current.mode != ComposeMode.FORWARD_AS_ATTACHMENT ||
            !current.forwardSourceLoadFailed ||
            current.isRetryingAttachments ||
            current.isLoading ||
            current.isSubmitting
        ) {
            return
        }
        _uiState.update { it.copy(isRetryingAttachments = true) }
        viewModelScope.launch {
            val staged = stageForwardSourceAttachment(emailId = refEmailId, subject = forwardSourceSubject)
            val latest = _uiState.value
            if (staged.attachment != null) {
                val mergedAttachments = (latest.attachments + staged.attachment).distinctBy { it.path }
                val knownSizes =
                    if (staged.knownSize != null) {
                        latest.attachmentSizes + (staged.attachment.path to staged.knownSize)
                    } else {
                        latest.attachmentSizes
                    }
                val mergedSizes = resolveAttachmentSizesOnIo(mergedAttachments, knownSizes)
                val totalBytes = mergedAttachments.sumOf { mergedSizes[it.path] ?: 0L }
                val sizeError =
                    if (totalBytes > MAX_COMPOSE_ATTACHMENT_BYTES) {
                        ErrorInfo(
                            message = "Attachments cannot exceed 25 MB total. Remove a file to continue.",
                            resId = R.string.error_attachments_too_large,
                        )
                    } else {
                        null
                    }
                val clearForwardSourceError =
                    sizeError == null && latest.errorResId == R.string.compose_error_forward_source_failed
                val updated =
                    latest.copy(
                        attachments = mergedAttachments,
                        attachmentSizes = mergedSizes,
                        forwardSourceLoadFailed = false,
                        isRetryingAttachments = false,
                        error =
                            when {
                                sizeError != null -> sizeError.message
                                clearForwardSourceError -> null
                                else -> latest.error
                            },
                        errorResId =
                            when {
                                sizeError != null -> sizeError.resId
                                clearForwardSourceError -> null
                                else -> latest.errorResId
                            },
                        errorArg =
                            when {
                                sizeError != null -> sizeError.arg
                                clearForwardSourceError -> null
                                else -> latest.errorArg
                            },
                    )
                _uiState.value = updated
                syncActiveStagedPaths(updated.attachments)
                persistState(updated)
            } else {
                _uiState.update { state ->
                    state.copy(
                        isRetryingAttachments = false,
                        forwardSourceLoadFailed = true,
                        error = "Couldn't load the original .eml source for forwarding.",
                        errorResId = R.string.compose_error_forward_source_failed,
                        errorArg = null,
                    )
                }
            }
        }
    }

    private fun onDraftContentMutated() {
        persistState(_uiState.value)
        if (isInitialized) {
            scheduleAutosave()
        }
    }

    private fun scheduleAutosave() {
        autosaveJob?.cancel()
        val current = _uiState.value
        if (!isInitialized ||
            current.status !is ComposeStatus.Editing ||
            current.isAutosaveBlockedByMissingAttachments ||
            current.isProcessingAttachments
        ) {
            return
        }
        autosaveJob =
            viewModelScope.launch {
                delay(autosaveDebounceMs)
                performAutosave()
            }
    }

    private enum class DraftPersistOutcome {
        SavedToServer,
        SavedLocally,
        Failed,
    }

    /**
     * Commits valid pending recipients and awaits draft persistence (server or durable local fallback)
     * before allowing Compose to close. Returns [ComposeCloseResult.Blocked] only if invalid pending
     * recipient text remains or if both server and local persistence fail.
     */
    suspend fun prepareToClose(
        discardInvalidPendingRecipients: Boolean = false,
        cancelStagingAttachments: Boolean = false,
    ): ComposeCloseResult {
        autosaveJob?.cancel()
        val initial = _uiState.value
        if (initial.status !is ComposeStatus.Editing) {
            return ComposeCloseResult.ReadyToClose
        }
        if (initial.isStagingAttachments) {
            if (cancelStagingAttachments) {
                cancelAllStagingAttachments()
            } else {
                return ComposeCloseResult.Blocked(
                    reason = ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS,
                )
            }
        }

        commitPendingInputs(
            reportInvalidError = false,
            scheduleAutosaveOnCommit = false,
        )

        if (discardInvalidPendingRecipients) {
            val beforeDiscard = _uiState.value
            if (beforeDiscard.toInput.isNotBlank() ||
                beforeDiscard.ccInput.isNotBlank() ||
                beforeDiscard.bccInput.isNotBlank()
            ) {
                _uiState.update { state ->
                    state.copy(
                        toInput = "",
                        ccInput = "",
                        bccInput = "",
                        error = null,
                        errorResId = null,
                        errorArg = null,
                    )
                }
                persistState(_uiState.value)
            }
        } else {
            val invalidTokens = invalidPendingRecipientTokens(_uiState.value)
            if (invalidTokens.isNotEmpty()) {
                return ComposeCloseResult.Blocked(
                    reason = ComposeCloseBlockReason.INVALID_PENDING_RECIPIENT,
                    invalidRecipients = invalidTokens,
                )
            }
        }

        return saveMutex.withLock {
            val state = _uiState.value
            if (state.status !is ComposeStatus.Editing) {
                return@withLock ComposeCloseResult.ReadyToClose
            }
            val pendingOutboxOpId = state.outboxOpId
            if (pendingOutboxOpId != null && !state.hasUnsavedChanges) {
                clearSavedState()
                _uiState.update { it.copy(outboxOpId = null) }
                runSuspendCatching { mailRepository.releaseOutboxEdit(pendingOutboxOpId) }
                cleanupStagedAttachments(state.attachments)
                return@withLock ComposeCloseResult.ReadyToClose
            }
            if (!hasMeaningfulDraftContent(state)) {
                return@withLock ComposeCloseResult.ReadyToClose
            }
            val fingerprint = computeFingerprint(state)
            if (!state.hasUnsavedChanges &&
                fingerprint == lastSavedFingerprint &&
                (state.draftSaveStatus == DraftSaveStatus.SAVED || state.draftSaveStatus == DraftSaveStatus.SAVED_LOCALLY)
            ) {
                return@withLock ComposeCloseResult.ReadyToClose
            }
            val accountId =
                state.selectedAccountId
                    ?: return@withLock ComposeCloseResult.Blocked(ComposeCloseBlockReason.PERSISTENCE_FAILED)

            when (
                persistDraftSnapshotLocked(
                    state = state,
                    accountId = accountId,
                    fingerprint = fingerprint,
                    showErrorOnTotalFailure = false,
                )
            ) {
                DraftPersistOutcome.SavedToServer,
                DraftPersistOutcome.SavedLocally,
                -> {
                    ComposeCloseResult.ReadyToClose
                }

                DraftPersistOutcome.Failed -> {
                    ComposeCloseResult.Blocked(ComposeCloseBlockReason.PERSISTENCE_FAILED)
                }
            }
        }
    }

    fun resumeLocalFallbackDraft(localDraftId: String) {
        val fallback = mailRepository.localFallbackDrafts.value.firstOrNull { it.id == localDraftId } ?: return
        autosaveJob?.cancel()
        viewModelScope.launch {
            val accounts = _uiState.value.accounts.ifEmpty { mailRepository.accounts.value }
            val settings = settingsRepository.settings.value
            val restored =
                buildUiStateFromLocalFallback(
                    fallback = fallback,
                    accounts = accounts,
                    settings = settings,
                )
            _uiState.value = restored
            lastSavedFingerprint = computeFingerprint(restored)
            persistState(restored)
        }
    }

    fun discardLocalFallbackDraft(localDraftId: String) {
        val entry = mailRepository.localFallbackDrafts.value.firstOrNull { it.id == localDraftId }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching {
                mailRepository.deleteLocalFallbackDraft(
                    localDraftId = localDraftId,
                    accountId = entry?.accountId,
                    draftEmailId = entry?.draftEmailId,
                )
            }
        }
    }

    /**
     * Flushes any pending unsaved draft edits when the Compose screen stops (`ON_STOP`)
     * without blocking typing or navigating away on its own.
     */
    fun onScreenStop() {
        autosaveJob?.cancel()
        val state = _uiState.value
        persistState(state)
        if (!isInitialized || state.status !is ComposeStatus.Editing || state.isAutosaveBlockedByMissingAttachments) return
        val hasPendingRecipient = state.toInput.isNotBlank() || state.ccInput.isNotBlank() || state.bccInput.isNotBlank()
        if (!state.hasUnsavedChanges && !hasPendingRecipient) return
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            performAutosave()
        }
    }

    private suspend fun performAutosave() {
        if (isAutosaveInFlight) {
            pendingResave = true
            return
        }
        saveMutex.withLock {
            isAutosaveInFlight = true
            try {
                do {
                    pendingResave = false
                    if (_uiState.value.status !is ComposeStatus.Editing) break
                    commitPendingInputs(
                        reportInvalidError = false,
                        scheduleAutosaveOnCommit = false,
                    )
                    val state = _uiState.value
                    if (!isInitialized || state.status !is ComposeStatus.Editing) break
                    if (state.isAutosaveBlockedByMissingAttachments || state.isProcessingAttachments) break
                    val accountId = state.selectedAccountId ?: break
                    if (state.error != null) break
                    if (state.isAttachmentsOverLimit) break
                    if (hasInvalidPendingRecipientInput(state)) break
                    if (!hasMeaningfulDraftContent(state)) break

                    val fingerprint = computeFingerprint(state)
                    if (fingerprint == lastSavedFingerprint && !state.hasUnsavedChanges) {
                        if (state.draftSaveStatus == DraftSaveStatus.IDLE) {
                            _uiState.update { it.copy(draftSaveStatus = DraftSaveStatus.SAVED) }
                        }
                        break
                    }

                    persistDraftSnapshotLocked(
                        state = state,
                        accountId = accountId,
                        fingerprint = fingerprint,
                        showErrorOnTotalFailure = false,
                    )
                } while (pendingResave)
            } finally {
                isAutosaveInFlight = false
            }
        }
    }

    private suspend fun persistDraftSnapshotLocked(
        state: ComposeUiState,
        accountId: String,
        fingerprint: String,
        showErrorOnTotalFailure: Boolean,
    ): DraftPersistOutcome {
        val draft = buildDraft(state, accountId)
        _uiState.update { it.copy(draftSaveStatus = DraftSaveStatus.SAVING) }

        val serverResult =
            if (state.isAutosaveBlockedByMissingAttachments) {
                Result.failure(IllegalStateException("Autosave paused while attachments are missing."))
            } else {
                runSuspendCatching {
                    mailRepository.saveDraft(
                        draft = draft,
                        localDraftId = state.localDraftId,
                        requestToken = sessionId,
                        replaceOutboxOpId = state.outboxOpId,
                    )
                }
            }
        if (serverResult.isSuccess) {
            lastSavedFingerprint = fingerprint
            val latest = _uiState.value
            val clearedOutboxOpId = if (latest.outboxOpId == state.outboxOpId) null else latest.outboxOpId
            val unchangedSinceSnapshot = computeFingerprint(latest) == fingerprint
            if (unchangedSinceSnapshot && latest.status is ComposeStatus.Editing) {
                val updated =
                    latest.copy(
                        localDraftId = null,
                        outboxOpId = clearedOutboxOpId,
                        draftSaveStatus = DraftSaveStatus.SAVED,
                        hasUnsavedChanges = false,
                    )
                _uiState.value = updated
                persistState(updated)
            } else if (!unchangedSinceSnapshot) {
                if ((latest.localDraftId != null && latest.localDraftId == state.localDraftId) ||
                    clearedOutboxOpId != latest.outboxOpId
                ) {
                    val updated =
                        latest.copy(
                            localDraftId = if (latest.localDraftId == state.localDraftId) null else latest.localDraftId,
                            outboxOpId = clearedOutboxOpId,
                        )
                    _uiState.value = updated
                    persistState(updated)
                }
                pendingResave = true
            }
            return DraftPersistOutcome.SavedToServer
        }

        val serverError = serverResult.exceptionOrNull()
        val effectiveLocalDraftId = state.localDraftId ?: UUID.randomUUID().toString()
        val fallbackSnapshot =
            buildLocalFallbackSnapshot(
                state = state,
                accountId = accountId,
                localDraftId = effectiveLocalDraftId,
            )
        val localResult =
            runSuspendCatching {
                mailRepository.saveLocalFallbackDraft(fallbackSnapshot)
            }
        if (localResult.isSuccess) {
            lastSavedFingerprint = fingerprint
            val latest = _uiState.value
            val unchangedSinceSnapshot = computeFingerprint(latest) == fingerprint
            if (unchangedSinceSnapshot && latest.status is ComposeStatus.Editing) {
                val updated =
                    latest.copy(
                        localDraftId = effectiveLocalDraftId,
                        draftSaveStatus = DraftSaveStatus.SAVED_LOCALLY,
                        hasUnsavedChanges = false,
                    )
                _uiState.value = updated
                persistState(updated)
            } else {
                val updated = latest.copy(localDraftId = effectiveLocalDraftId)
                _uiState.value = updated
                persistState(updated)
                if (!unchangedSinceSnapshot) {
                    pendingResave = true
                }
            }
            return DraftPersistOutcome.SavedLocally
        }

        val failureCause = localResult.exceptionOrNull() ?: serverError ?: IllegalStateException("Failed to save draft.")
        val latest = _uiState.value
        if (latest.status is ComposeStatus.Editing) {
            val info =
                if (showErrorOnTotalFailure) {
                    friendlyError(failureCause, R.string.compose_error_save_draft_failed, "Failed to save draft.")
                } else {
                    null
                }
            _uiState.update {
                it.copy(
                    draftSaveStatus = DraftSaveStatus.IDLE,
                    hasUnsavedChanges = true,
                    error = info?.message ?: it.error,
                    errorResId = info?.resId ?: it.errorResId,
                    errorArg = info?.arg ?: it.errorArg,
                )
            }
        }
        return DraftPersistOutcome.Failed
    }

    /**
     * Validates account, pending recipient inputs, recipient presence, and 25 MB total attachment
     * size before opening the schedule sheet or submitting a message.
     * Returns the validated account ID if ready, or `null` after populating the inline error state.
     */
    private fun validateReadyToSend(): String? {
        if (_uiState.value.isSubmitting ||
            _uiState.value.isLoading ||
            _uiState.value.isProcessingAttachments ||
            pendingOverLimitImages.isNotEmpty()
        ) {
            return null
        }
        if (!commitPendingInputs()) return null
        val state = _uiState.value
        val accountId = state.selectedAccountId
        if (accountId == null) {
            _uiState.update {
                it.copy(
                    error = "Add an email account before sending.",
                    errorResId = R.string.compose_error_no_account_send,
                    errorArg = null,
                )
            }
            return null
        }
        if (state.to.isEmpty() && state.cc.isEmpty() && state.bcc.isEmpty()) {
            _uiState.update {
                it.copy(
                    error = "Add at least one recipient.",
                    errorResId = R.string.compose_error_no_recipient,
                    errorArg = null,
                )
            }
            return null
        }
        if (state.totalAttachmentBytes > MAX_COMPOSE_ATTACHMENT_BYTES) {
            _uiState.update {
                it.copy(
                    error = "Attachments cannot exceed 25 MB total. Remove a file to continue.",
                    errorResId = R.string.error_attachments_too_large,
                    errorArg = null,
                )
            }
            return null
        }
        return accountId
    }

    private fun placeholderFingerprint(
        subject: String,
        body: String,
    ): String = "$subject\u0000$body"

    private fun shouldPromptForgottenAttachment(state: ComposeUiState): Boolean =
        state.attachments.isEmpty() &&
            !state.isProcessingAttachments &&
            hasForgottenAttachmentCue(state.subject, state.body)

    /**
     * Pre-validates the current draft before opening [ScheduleSendSheet].
     * Clears stale inline errors and returns `true` only when the draft is ready to schedule.
     * If unresolved template placeholders remain in [ComposeUiState.subject] or [ComposeUiState.body],
     * stores a pending schedule dispatch prompt and returns `false`.
     * If a forgotten-attachment cue matches with no attached or staging files (and
     * [ignoreForgottenAttachment] is `false`), stores [PendingForgottenAttachmentAction.SCHEDULE_SEND]
     * and returns `false`.
     */
    fun prepareScheduleSend(ignoreForgottenAttachment: Boolean = false): Boolean {
        validateReadyToSend() ?: return false
        if (_uiState.value.error != null || _uiState.value.errorResId != null) {
            _uiState.update {
                it.copy(
                    error = null,
                    errorResId = null,
                    errorArg = null,
                )
            }
        }
        val state = _uiState.value
        val bypassPlaceholderMatches =
            bypassPlaceholderGuardOnceForScheduleFingerprint != null &&
                bypassPlaceholderGuardOnceForScheduleFingerprint ==
                placeholderFingerprint(state.subject, state.body)
        if (!bypassPlaceholderMatches) {
            val unresolved = TemplatePlaceholders.extract(state.subject, state.body)
            if (unresolved.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        pendingPlaceholderDispatch =
                            PendingPlaceholderDispatch.Schedule(
                                placeholders = unresolved,
                                scheduledAtMillis = null,
                            ),
                    )
                }
                return false
            }
        }
        if (!ignoreForgottenAttachment && shouldPromptForgottenAttachment(state)) {
            _uiState.update {
                it.copy(
                    pendingForgottenAttachmentAction = PendingForgottenAttachmentAction.SCHEDULE_SEND,
                )
            }
            return false
        }
        return true
    }

    fun confirmForgottenAttachmentPrompt() {
        val pending = _uiState.value.pendingForgottenAttachmentAction ?: return
        _uiState.update { it.copy(pendingForgottenAttachmentAction = null) }
        when (pending) {
            PendingForgottenAttachmentAction.SEND -> {
                sendInternal(
                    ignoreUnresolvedPlaceholders = false,
                    ignoreForgottenAttachment = true,
                    ignoreSendConfirmation = true,
                )
            }

            PendingForgottenAttachmentAction.SCHEDULE_SEND -> {
                if (prepareScheduleSend(ignoreForgottenAttachment = true)) {
                    _uiState.update { it.copy(pendingScheduleSheetOpen = true) }
                }
            }
        }
    }

    fun dismissForgottenAttachmentPrompt() {
        val pending = _uiState.value.pendingForgottenAttachmentAction
        if (pending == PendingForgottenAttachmentAction.SEND) {
            bypassPlaceholderGuardOnceForSendFingerprint = null
        } else if (pending == PendingForgottenAttachmentAction.SCHEDULE_SEND) {
            bypassPlaceholderGuardOnceForScheduleFingerprint = null
        }
        _uiState.update { it.copy(pendingForgottenAttachmentAction = null) }
    }

    fun dismissUnresolvedPlaceholdersPrompt() {
        _uiState.update { it.copy(pendingPlaceholderDispatch = null) }
    }

    fun consumePendingScheduleSheetOpen() {
        _uiState.update { it.copy(pendingScheduleSheetOpen = false) }
    }

    fun clearSchedulePlaceholderBypass() {
        bypassPlaceholderGuardOnceForScheduleFingerprint = null
    }

    /**
     * Substitutes entered [values] into the current draft's subject and body for a pending
     * pre-send or pre-schedule placeholder prompt.
     *
     * If any placeholders remain unresolved after substitution, keeps the prompt open with only
     * the remaining tokens so the user can fill them or explicitly choose to send/schedule anyway.
     */
    fun confirmUnresolvedPlaceholders(values: Map<String, String>) {
        val pending = _uiState.value.pendingPlaceholderDispatch ?: return
        val current = _uiState.value
        val updatedSubject = TemplatePlaceholders.substitute(current.subject, values)
        val updatedBlocks =
            current.blocks.map { block ->
                when (block) {
                    is ComposeBlock.Text -> {
                        val sub = TemplatePlaceholders.substitute(block.value.text, values)
                        if (sub == block.value.text) {
                            block
                        } else {
                            block.copy(
                                value =
                                    block.value.copy(
                                        text = sub,
                                        selection =
                                            TextRange(
                                                block.value.selection.start
                                                    .coerceIn(0, sub.length),
                                                block.value.selection.end
                                                    .coerceIn(0, sub.length),
                                            ),
                                    ),
                            )
                        }
                    }

                    is ComposeBlock.InlineImage,
                    is ComposeBlock.PendingInlineImage,
                    -> {
                        block
                    }
                }
            }
        val updatedBody = blocksToBodyText(updatedBlocks)
        val subjectChanged = updatedSubject != current.subject
        val bodyChanged = updatedBody != current.body
        if (bodyChanged) {
            pushBodyHistory(current)
        }
        val updatedActiveBlock =
            updatedBlocks.filterIsInstance<ComposeBlock.Text>().firstOrNull { it.id == current.activeTextBlockId }
                ?: updatedBlocks.filterIsInstance<ComposeBlock.Text>().first()
        val updatedBodyValue = updatedActiveBlock.value
        val remaining = TemplatePlaceholders.extract(updatedSubject, updatedBody)
        val nextPending =
            if (remaining.isNotEmpty()) {
                when (pending) {
                    is PendingPlaceholderDispatch.Send -> {
                        PendingPlaceholderDispatch.Send(remaining)
                    }

                    is PendingPlaceholderDispatch.Schedule -> {
                        pending.copy(placeholders = remaining)
                    }
                }
            } else {
                null
            }
        _uiState.update { state ->
            state.copy(
                subject = updatedSubject,
                body = updatedBody,
                bodyValue = updatedBodyValue,
                blocks = updatedBlocks,
                activeTextBlockId = updatedActiveBlock.id,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = state.hasUnsavedChanges || subjectChanged || bodyChanged,
                draftSaveStatus =
                    if (subjectChanged || bodyChanged) {
                        clearedDraftSaveStatus(state.draftSaveStatus)
                    } else {
                        state.draftSaveStatus
                    },
                pendingPlaceholderDispatch = nextPending,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        if (remaining.isNotEmpty()) {
            if (subjectChanged || bodyChanged) {
                onDraftContentMutated()
            }
            return
        }
        when (pending) {
            is PendingPlaceholderDispatch.Send -> {
                sendInternal(
                    ignoreUnresolvedPlaceholders = true,
                    ignoreForgottenAttachment = false,
                )
            }

            is PendingPlaceholderDispatch.Schedule -> {
                val scheduledAtMillis = pending.scheduledAtMillis
                if (scheduledAtMillis != null) {
                    scheduleSendInternal(
                        scheduledAtMillis = scheduledAtMillis,
                        ignoreUnresolvedPlaceholders = true,
                    )
                } else {
                    if (subjectChanged || bodyChanged) {
                        onDraftContentMutated()
                    }
                    if (shouldPromptForgottenAttachment(_uiState.value)) {
                        _uiState.update {
                            it.copy(
                                pendingForgottenAttachmentAction = PendingForgottenAttachmentAction.SCHEDULE_SEND,
                            )
                        }
                    } else {
                        _uiState.update { it.copy(pendingScheduleSheetOpen = true) }
                    }
                }
            }
        }
    }

    /**
     * Bypasses the unresolved placeholder guard for the single pending send or schedule dispatch,
     * preserving literal `{{token}}` markers verbatim.
     */
    fun dispatchIgnoringUnresolvedPlaceholders() {
        val pending = _uiState.value.pendingPlaceholderDispatch ?: return
        _uiState.update { it.copy(pendingPlaceholderDispatch = null) }
        when (pending) {
            is PendingPlaceholderDispatch.Send -> {
                sendInternal(
                    ignoreUnresolvedPlaceholders = true,
                    ignoreForgottenAttachment = false,
                    ignoreSendConfirmation = true,
                )
            }

            is PendingPlaceholderDispatch.Schedule -> {
                val scheduledAtMillis = pending.scheduledAtMillis
                if (scheduledAtMillis != null) {
                    scheduleSendInternal(
                        scheduledAtMillis = scheduledAtMillis,
                        ignoreUnresolvedPlaceholders = true,
                    )
                } else {
                    val state = _uiState.value
                    bypassPlaceholderGuardOnceForScheduleFingerprint =
                        placeholderFingerprint(state.subject, state.body)
                    if (shouldPromptForgottenAttachment(state)) {
                        _uiState.update {
                            it.copy(
                                pendingForgottenAttachmentAction = PendingForgottenAttachmentAction.SCHEDULE_SEND,
                            )
                        }
                    } else {
                        _uiState.update { it.copy(pendingScheduleSheetOpen = true) }
                    }
                }
            }
        }
    }

    fun send(ignoreForgottenAttachment: Boolean = false) {
        sendInternal(
            ignoreUnresolvedPlaceholders = false,
            ignoreForgottenAttachment = ignoreForgottenAttachment,
        )
    }

    fun confirmSendPrompt() {
        if (!_uiState.value.pendingSendConfirmation) return
        _uiState.update { it.copy(pendingSendConfirmation = false) }
        sendInternal(
            ignoreUnresolvedPlaceholders = true,
            ignoreForgottenAttachment = true,
            ignoreSendConfirmation = true,
        )
    }

    fun dismissSendPrompt() {
        if (!_uiState.value.pendingSendConfirmation) return
        _uiState.update { it.copy(pendingSendConfirmation = false) }
    }

    private fun sendInternal(
        ignoreUnresolvedPlaceholders: Boolean,
        ignoreForgottenAttachment: Boolean,
        ignoreSendConfirmation: Boolean = false,
    ) {
        if (_uiState.value.isProcessingAttachments || pendingOverLimitImages.isNotEmpty()) return
        autosaveJob?.cancel()
        val accountId = validateReadyToSend() ?: return
        val followUpAtMillis = _uiState.value.followUpAtMillis
        if (followUpAtMillis != null && followUpAtMillis <= System.currentTimeMillis()) {
            _uiState.update {
                it.copy(
                    error = "Choose a future follow-up time or remove the reminder.",
                    errorResId = R.string.compose_follow_up_past_time_error,
                    errorArg = null,
                )
            }
            return
        }
        val state = _uiState.value
        val currentFingerprint = placeholderFingerprint(state.subject, state.body)
        val bypassSendPlaceholder =
            bypassPlaceholderGuardOnceForSendFingerprint != null &&
                bypassPlaceholderGuardOnceForSendFingerprint == currentFingerprint
        bypassPlaceholderGuardOnceForSendFingerprint = null
        if (!ignoreUnresolvedPlaceholders && !bypassSendPlaceholder) {
            val unresolved = TemplatePlaceholders.extract(state.subject, state.body)
            if (unresolved.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        pendingPlaceholderDispatch = PendingPlaceholderDispatch.Send(unresolved),
                        error = null,
                        errorResId = null,
                        errorArg = null,
                    )
                }
                return
            }
        }
        if (!ignoreForgottenAttachment && shouldPromptForgottenAttachment(state)) {
            if (ignoreUnresolvedPlaceholders || bypassSendPlaceholder) {
                bypassPlaceholderGuardOnceForSendFingerprint = currentFingerprint
            }
            _uiState.update {
                it.copy(
                    pendingForgottenAttachmentAction = PendingForgottenAttachmentAction.SEND,
                    error = null,
                    errorResId = null,
                    errorArg = null,
                )
            }
            return
        }

        if (!ignoreSendConfirmation && settingsRepository.settings.value.confirmBeforeSending) {
            _uiState.update {
                it.copy(
                    pendingSendConfirmation = true,
                    pendingForgottenAttachmentAction = null,
                    error = null,
                    errorResId = null,
                    errorArg = null,
                )
            }
            return
        }

        val undoDelaySeconds = settingsRepository.settings.value.undoSendDelaySeconds
        _uiState.update {
            it.copy(
                status = ComposeStatus.Sending,
                pendingUndo = null,
                pendingForgottenAttachmentAction = null,
                pendingSendConfirmation = false,
                missingAttachmentNames = emptyList(),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        if (undoDelaySeconds > 0) {
            operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
                saveMutex.withLock {
                    val lockedState = _uiState.value
                    val lockedDraft = buildDraft(lockedState, accountId)
                    val restoreParams = snapshotToInitialParams(lockedState, accountId)
                    val lockedAttachmentsSnapshot = lockedState.attachments
                    runSuspendCatching {
                        mailRepository.sendWithUndo(
                            draft = lockedDraft,
                            holdMs = undoDelaySeconds * 1_000L,
                            localDraftId = lockedState.localDraftId,
                            replaceOutboxOpId = lockedState.outboxOpId,
                            onUndo = { onUndoSend(restoreParams) },
                            onCommitted = { cleanupStagedAttachments(lockedAttachmentsSnapshot) },
                        )
                    }.onSuccess {
                        outboxCommitHandedOffToUndo = lockedState.outboxOpId != null
                        clearSavedState()
                        _uiState.update {
                            it.copy(
                                status = ComposeStatus.Sent,
                                hasUnsavedChanges = false,
                                localDraftId = null,
                                outboxOpId = null,
                            )
                        }
                    }.onFailure { err ->
                        val info = friendlyError(err, R.string.compose_error_send_failed, "Failed to send message.")
                        _uiState.update {
                            it.copy(
                                status = ComposeStatus.Editing,
                                error = info.message,
                                errorResId = info.resId,
                                errorArg = info.arg,
                            )
                        }
                    }
                }
            }
            return
        }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            saveMutex.withLock {
                val lockedState = _uiState.value
                val lockedDraft = buildDraft(lockedState, accountId)
                val attachmentsSnapshot = lockedState.attachments
                runSuspendCatching {
                    mailRepository.send(
                        draft = lockedDraft,
                        localDraftId = lockedState.localDraftId,
                        replaceOutboxOpId = lockedState.outboxOpId,
                    )
                }.onSuccess {
                    clearSavedState()
                    cleanupStagedAttachments(attachmentsSnapshot)
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.Queued,
                            hasUnsavedChanges = false,
                            localDraftId = null,
                            outboxOpId = null,
                        )
                    }
                }.onFailure { err ->
                    val info = friendlyError(err, R.string.compose_error_send_failed, "Failed to send message.")
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.Editing,
                            error = info.message,
                            errorResId = info.resId,
                            errorArg = info.arg,
                        )
                    }
                }
            }
        }
    }

    fun setFollowUpReminder(remindAtMillis: Long) {
        if (_uiState.value.isSubmitting || _uiState.value.isLoading) return
        _uiState.update { state ->
            state.copy(
                followUpAtMillis = remindAtMillis,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    fun clearFollowUpReminder() {
        if (_uiState.value.isSubmitting || _uiState.value.isLoading) return
        _uiState.update { state ->
            state.copy(
                followUpAtMillis = null,
                hasUnsavedChanges = true,
                draftSaveStatus = clearedDraftSaveStatus(state.draftSaveStatus),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        onDraftContentMutated()
    }

    fun scheduleSend(scheduledAtMillis: Long) {
        scheduleSendInternal(
            scheduledAtMillis = scheduledAtMillis,
            ignoreUnresolvedPlaceholders = false,
        )
    }

    private fun scheduleSendInternal(
        scheduledAtMillis: Long,
        ignoreUnresolvedPlaceholders: Boolean,
    ) {
        if (_uiState.value.isProcessingAttachments || pendingOverLimitImages.isNotEmpty()) return
        autosaveJob?.cancel()
        val accountId = validateReadyToSend() ?: return
        if (scheduledAtMillis <= System.currentTimeMillis()) {
            _uiState.update {
                it.copy(
                    error = "Choose a future date and time.",
                    errorResId = R.string.schedule_send_error_past_time,
                    errorArg = null,
                )
            }
            return
        }
        val followUpAtMillis = _uiState.value.followUpAtMillis
        if (followUpAtMillis != null && followUpAtMillis <= scheduledAtMillis) {
            _uiState.update {
                it.copy(
                    error = "Follow-up reminder must be after scheduled send time.",
                    errorResId = R.string.compose_follow_up_after_schedule_error,
                    errorArg = null,
                )
            }
            return
        }
        val state = _uiState.value
        val bypassFingerprint = bypassPlaceholderGuardOnceForScheduleFingerprint
        bypassPlaceholderGuardOnceForScheduleFingerprint = null
        val bypassMatchesCurrentDraft =
            bypassFingerprint != null &&
                bypassFingerprint == placeholderFingerprint(state.subject, state.body)
        if (!ignoreUnresolvedPlaceholders && !bypassMatchesCurrentDraft) {
            val unresolved = TemplatePlaceholders.extract(state.subject, state.body)
            if (unresolved.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        pendingPlaceholderDispatch =
                            PendingPlaceholderDispatch.Schedule(
                                placeholders = unresolved,
                                scheduledAtMillis = scheduledAtMillis,
                            ),
                        error = null,
                        errorResId = null,
                        errorArg = null,
                    )
                }
                return
            }
        }

        _uiState.update {
            it.copy(
                status = ComposeStatus.Sending,
                pendingUndo = null,
                missingAttachmentNames = emptyList(),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            saveMutex.withLock {
                val lockedState = _uiState.value
                val lockedDraft = buildDraft(lockedState, accountId)
                val attachmentsSnapshot = lockedState.attachments
                runSuspendCatching {
                    mailRepository.scheduleSend(
                        draft = lockedDraft,
                        scheduledAtMillis = scheduledAtMillis,
                        localDraftId = lockedState.localDraftId,
                        replaceOutboxOpId = lockedState.outboxOpId,
                    )
                }.onSuccess {
                    clearSavedState()
                    cleanupStagedAttachments(attachmentsSnapshot)
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.Queued,
                            hasUnsavedChanges = false,
                            localDraftId = null,
                            outboxOpId = null,
                        )
                    }
                }.onFailure { err ->
                    val info = friendlyError(err, R.string.compose_error_send_failed, "Failed to send message.")
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.Editing,
                            error = info.message,
                            errorResId = info.resId,
                            errorArg = info.arg,
                        )
                    }
                }
            }
        }
    }

    private fun snapshotToInitialParams(
        state: ComposeUiState,
        accountId: String,
    ): ComposeInitialParams =
        ComposeInitialParams(
            mode = state.mode,
            accountId = accountId,
            replyToEmailId = state.inReplyToEmailId ?: initialParams.replyToEmailId,
            draftEmailId = state.draftEmailId,
            threadId = initialParams.threadId,
            mailboxId = initialParams.mailboxId,
            prefillTo = state.to.map(::formatAddressForPrefill),
            prefillCc = state.cc.map(::formatAddressForPrefill),
            prefillBcc = state.bcc.map(::formatAddressForPrefill),
            prefillSubject = state.subject,
            prefillBody = state.body,
            sharedAttachments = state.attachments,
            prefillQuotedText = state.quotedText,
            prefillFromEmail = state.selectedFrom?.email,
            prefillFromName = state.selectedFrom?.name,
            prefillReplyToEmail = state.replyTo?.email,
            prefillSignature = state.signature,
            prefillSignaturePlacement = state.signaturePlacement,
            prefillIncludeSentFromFooter = state.includeSentFromFooter,
            outboxOpId = state.outboxOpId,
            prefillFollowUpAtMillis = state.followUpAtMillis,
            prefillBlocks = state.blocks,
            restoreExactPrefill = true,
        )

    fun saveDraft() {
        if (_uiState.value.isSubmitting ||
            _uiState.value.isLoading ||
            _uiState.value.isProcessingAttachments ||
            pendingOverLimitImages.isNotEmpty()
        ) {
            return
        }
        autosaveJob?.cancel()
        if (!commitPendingInputs()) return
        val state = _uiState.value
        val accountId = state.selectedAccountId
        if (accountId == null) {
            _uiState.update {
                it.copy(
                    error = "No account available to save draft.",
                    errorResId = R.string.compose_error_no_account_draft,
                    errorArg = null,
                )
            }
            return
        }

        val fingerprint = computeFingerprint(state)
        _uiState.update {
            it.copy(
                draftSaveStatus = DraftSaveStatus.SAVING,
                missingAttachmentNames = emptyList(),
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            saveMutex.withLock {
                persistDraftSnapshotLocked(
                    state = state,
                    accountId = accountId,
                    fingerprint = fingerprint,
                    showErrorOnTotalFailure = true,
                )
            }
        }
    }

    fun discardDraft() {
        autosaveJob?.cancel()
        if (_uiState.value.isSending) return
        cancelAllStagingAttachments()
        val state = _uiState.value
        val accountId = state.selectedAccountId
        val draftId = state.draftEmailId
        val localDraftId = state.localDraftId
        val outboxOpId = state.outboxOpId
        val attachmentsSnapshot = state.attachments
        clearSavedState()
        _uiState.update {
            it.copy(
                status = ComposeStatus.Discarded,
                pendingUndo = null,
                hasUnsavedChanges = false,
                draftEmailId = null,
                localDraftId = null,
                outboxOpId = null,
                draftSaveStatus = DraftSaveStatus.IDLE,
                missingAttachmentNames = emptyList(),
            )
        }
        if ((accountId != null && draftId != null) || localDraftId != null || outboxOpId != null) {
            operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
                saveMutex.withLock {
                    if (outboxOpId != null) {
                        runSuspendCatching { mailRepository.releaseOutboxEdit(outboxOpId) }
                    }
                    if (accountId != null && draftId != null) {
                        runSuspendCatching {
                            mailRepository.deleteDraft(
                                accountId = accountId,
                                emailId = draftId,
                                localDraftId = localDraftId,
                            )
                        }.onSuccess { cleanupStagedAttachments(attachmentsSnapshot) }
                    } else if (localDraftId != null) {
                        runSuspendCatching {
                            mailRepository.deleteLocalFallbackDraft(
                                localDraftId = localDraftId,
                                accountId = accountId,
                                draftEmailId = draftId,
                            )
                        }.onSuccess { cleanupStagedAttachments(attachmentsSnapshot) }
                    } else {
                        cleanupStagedAttachments(attachmentsSnapshot)
                    }
                }
            }
        } else {
            operationScope.launch(ioDispatcher) {
                cleanupStagedAttachments(attachmentsSnapshot)
            }
        }
    }

    internal fun commitPendingInputs(
        reportInvalidError: Boolean = true,
        scheduleAutosaveOnCommit: Boolean = true,
    ): Boolean {
        val toOk =
            if (_uiState.value.toInput.isNotBlank()) {
                commitRecipientInput(
                    field = RecipientField.TO,
                    reportInvalidError = reportInvalidError,
                    scheduleAutosaveOnCommit = scheduleAutosaveOnCommit,
                )
            } else {
                true
            }
        val ccOk =
            if (_uiState.value.ccInput.isNotBlank()) {
                commitRecipientInput(
                    field = RecipientField.CC,
                    reportInvalidError = reportInvalidError,
                    scheduleAutosaveOnCommit = scheduleAutosaveOnCommit,
                )
            } else {
                true
            }
        val bccOk =
            if (_uiState.value.bccInput.isNotBlank()) {
                commitRecipientInput(
                    field = RecipientField.BCC,
                    reportInvalidError = reportInvalidError,
                    scheduleAutosaveOnCommit = scheduleAutosaveOnCommit,
                )
            } else {
                true
            }
        val current = _uiState.value
        return toOk && ccOk && bccOk &&
            current.toInput.isBlank() &&
            current.ccInput.isBlank() &&
            current.bccInput.isBlank()
    }

    private fun invalidPendingRecipientTokens(state: ComposeUiState): List<String> =
        listOf(state.toInput, state.ccInput, state.bccInput)
            .map { it.trim() }
            .filter { it.isNotEmpty() && parseAddress(it) == null }

    private fun hasInvalidPendingRecipientInput(state: ComposeUiState): Boolean = invalidPendingRecipientTokens(state).isNotEmpty()

    private fun hasMeaningfulDraftContent(state: ComposeUiState): Boolean =
        state.draftEmailId != null ||
            state.localDraftId != null ||
            state.to.isNotEmpty() ||
            state.cc.isNotEmpty() ||
            state.bcc.isNotEmpty() ||
            state.toInput.isNotBlank() ||
            state.ccInput.isNotBlank() ||
            state.bccInput.isNotBlank() ||
            state.subject.isNotBlank() ||
            state.body.isNotBlank() ||
            state.attachments.isNotEmpty() ||
            state.followUpAtMillis != null

    internal fun computeFingerprint(state: ComposeUiState): String =
        buildString {
            append(state.selectedAccountId.orEmpty()).append('|')
            append(state.selectedFrom?.let(::formatAddressForStorage).orEmpty()).append('|')
            append(state.replyTo?.let(::formatAddressForStorage).orEmpty()).append('|')
            append(state.to.joinToString(",") { formatAddressForStorage(it) }).append('|')
            append(state.cc.joinToString(",") { formatAddressForStorage(it) }).append('|')
            append(state.bcc.joinToString(",") { formatAddressForStorage(it) }).append('|')
            append(state.toInput.trim()).append('|')
            append(state.ccInput.trim()).append('|')
            append(state.bccInput.trim()).append('|')
            append(state.subject.trim()).append('|')
            append(state.body).append('|')
            append(
                state.blocks
                    .filterIsInstance<ComposeBlock.InlineImage>()
                    .joinToString(",") { "${it.contentId}:${it.displaySize.name}" },
            ).append('|')
            append(state.signature).append('|')
            append(state.signaturePlacement.name).append('|')
            append(state.includeSentFromFooter).append('|')
            append(state.quotedText.orEmpty()).append('|')
            append(state.inReplyToEmailId.orEmpty()).append('|')
            append(state.attachments.joinToString(",") { "${it.path}:${it.filename}" }).append('|')
            append(state.followUpAtMillis?.toString().orEmpty())
        }

    private fun persistState(state: ComposeUiState) {
        if (state.status is ComposeStatus.Sent || state.status is ComposeStatus.Discarded) return
        savedStateHandle[KEY_HAS_SAVED_STATE] = true
        savedStateHandle[KEY_ACCOUNT_ID] = state.selectedAccountId
        savedStateHandle[KEY_FROM] = state.selectedFrom?.let(::formatAddressForStorage)
        savedStateHandle[KEY_REPLY_TO] = state.replyTo?.let(::formatAddressForStorage)
        savedStateHandle[KEY_TO] = ArrayList(state.to.map(::formatAddressForStorage))
        savedStateHandle[KEY_CC] = ArrayList(state.cc.map(::formatAddressForStorage))
        savedStateHandle[KEY_BCC] = ArrayList(state.bcc.map(::formatAddressForStorage))
        savedStateHandle[KEY_TO_INPUT] = state.toInput
        savedStateHandle[KEY_CC_INPUT] = state.ccInput
        savedStateHandle[KEY_BCC_INPUT] = state.bccInput
        savedStateHandle[KEY_SHOW_CC_BCC] = state.showCcBcc
        savedStateHandle[KEY_SUBJECT] = state.subject
        savedStateHandle[KEY_BODY] = state.body
        savedStateHandle[KEY_BLOCKS] = encodePersistedBlocks(state.blocks)
        savedStateHandle[KEY_DRAFT_EMAIL_ID] = state.draftEmailId
        savedStateHandle[KEY_LOCAL_DRAFT_ID] = state.localDraftId
        savedStateHandle[KEY_OUTBOX_OP_ID] = state.outboxOpId
        savedStateHandle[KEY_FOLLOW_UP_AT_MILLIS] = state.followUpAtMillis
        savedStateHandle[KEY_IN_REPLY_TO_EMAIL_ID] = state.inReplyToEmailId
        savedStateHandle[KEY_QUOTED_TEXT] = state.quotedText
        savedStateHandle[KEY_SIGNATURE] = state.signature
        savedStateHandle[KEY_SIGNATURE_PLACEMENT] = state.signaturePlacement.name
        savedStateHandle[KEY_INCLUDE_SENT_FROM_FOOTER] = state.includeSentFromFooter
        savedStateHandle[KEY_HAS_UNSAVED_CHANGES] = state.hasUnsavedChanges
        savedStateHandle[KEY_ATTACHMENTS] = encodePersistedAttachments(state.attachments)
        savedStateHandle[KEY_MISSING_ATTACHMENTS] = ArrayList(state.missingAttachmentNames)
    }

    private fun clearSavedState() {
        savedStateHandle[KEY_HAS_SAVED_STATE] = false
        savedStateHandle.remove<String>(KEY_ACCOUNT_ID)
        savedStateHandle.remove<String>(KEY_FROM)
        savedStateHandle.remove<String>(KEY_REPLY_TO)
        savedStateHandle.remove<ArrayList<String>>(KEY_TO)
        savedStateHandle.remove<ArrayList<String>>(KEY_CC)
        savedStateHandle.remove<ArrayList<String>>(KEY_BCC)
        savedStateHandle.remove<String>(KEY_TO_INPUT)
        savedStateHandle.remove<String>(KEY_CC_INPUT)
        savedStateHandle.remove<String>(KEY_BCC_INPUT)
        savedStateHandle.remove<Boolean>(KEY_SHOW_CC_BCC)
        savedStateHandle.remove<String>(KEY_SUBJECT)
        savedStateHandle.remove<String>(KEY_BODY)
        savedStateHandle.remove<String>(KEY_BLOCKS)
        savedStateHandle.remove<String>(KEY_DRAFT_EMAIL_ID)
        savedStateHandle.remove<String>(KEY_LOCAL_DRAFT_ID)
        savedStateHandle.remove<String>(KEY_OUTBOX_OP_ID)
        savedStateHandle.remove<Long>(KEY_FOLLOW_UP_AT_MILLIS)
        savedStateHandle.remove<String>(KEY_IN_REPLY_TO_EMAIL_ID)
        savedStateHandle.remove<String>(KEY_QUOTED_TEXT)
        savedStateHandle.remove<String>(KEY_SIGNATURE)
        savedStateHandle.remove<String>(KEY_SIGNATURE_PLACEMENT)
        savedStateHandle.remove<Boolean>(KEY_INCLUDE_SENT_FROM_FOOTER)
        savedStateHandle.remove<Boolean>(KEY_HAS_UNSAVED_CHANGES)
        savedStateHandle.remove<String>(KEY_ATTACHMENTS)
        savedStateHandle.remove<ArrayList<String>>(KEY_MISSING_ATTACHMENTS)
    }

    private suspend fun resolveAttachmentSizeOnIo(path: String): Long =
        withContext(ioDispatcher) {
            resolveAttachmentSize(path)
        }

    private suspend fun resolveAttachmentSizesOnIo(
        attachments: List<OutgoingAttachment>,
        knownSizes: Map<String, Long> = emptyMap(),
    ): Map<String, Long> =
        if (attachments.isEmpty()) {
            emptyMap()
        } else {
            withContext(ioDispatcher) {
                resolveAttachmentSizes(attachments, knownSizes)
            }
        }

    private fun activeInFlightStagingPaths(): List<String> =
        stagingTasks.values.mapNotNull { it.destPath.get() } +
            inlinePhotoStagingTasks.values.mapNotNull { it.destPath.get() }

    private suspend fun syncActiveStagedPaths(attachments: List<OutgoingAttachment>) {
        val pendingUndoPath =
            (_uiState.value.pendingUndo as? ComposeUndoAction.RemovedAttachment)?.attachment?.path
        val inFlightPaths = activeInFlightStagingPaths()
        val imageSizeTrackedPaths =
            buildList {
                pendingOverLimitImages.values.forEach { add(it.attachment.path) }
                compressibleImageRecords.values.forEach { record ->
                    add(record.originalAttachment.path)
                    record.variants.values.forEach { add(it.attachment.path) }
                }
            }
        val paths =
            buildList(attachments.size + inFlightPaths.size + imageSizeTrackedPaths.size + if (pendingUndoPath != null) 1 else 0) {
                attachments.forEach { add(it.path) }
                addAll(inFlightPaths)
                addAll(imageSizeTrackedPaths)
                if (pendingUndoPath != null) {
                    add(pendingUndoPath)
                }
            }
        withContext(ioDispatcher) {
            paths.forEach { path ->
                if (ComposeAttachmentStaging.isManagedPath(path, attachmentCacheDir)) {
                    sessionStagedPaths += path
                }
            }
            ComposeAttachmentStaging.updateActivePaths(sessionId, paths)
        }
    }

    private fun releaseOutboxEditAsync(
        opId: String,
        attachments: List<OutgoingAttachment>,
    ) {
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching { mailRepository.releaseOutboxEdit(opId) }
            cleanupStagedAttachments(attachments)
        }
    }

    private fun snapshotAndClearOutboxStagedPaths(): List<String> {
        val snapshot = outboxStagedAttachmentPaths.toList()
        outboxStagedAttachmentPaths.removeAll(snapshot.toSet())
        return snapshot
    }

    private fun deleteOutboxStagedFiles(paths: Collection<String>) {
        for (path in paths) {
            runCatching {
                val file = File(path)
                if (file.isFile) {
                    file.delete()
                }
            }
        }
    }

    private suspend fun cleanupStagedAttachments(attachments: List<OutgoingAttachment>) {
        imageSizeComputationJob?.cancel()
        imageSizeApplyJob?.cancel()
        val imageVariantPathsToDelete =
            buildSet {
                addAll(resizedVariantPaths)
                pendingOverLimitImages.values.forEach { add(it.attachment.path) }
                compressibleImageRecords.values.forEach { record ->
                    record.variants.values.forEach { variant ->
                        if (variant.attachment.path != record.originalAttachment.path) {
                            add(variant.attachment.path)
                        }
                    }
                }
            }
        val originalRecordPaths = compressibleImageRecords.keys.toSet()
        val pathsToDelete =
            (sessionStagedPaths.toSet() + attachments.map { it.path } + originalRecordPaths + imageVariantPathsToDelete).toSet()
        val outboxPathsToDelete = snapshotAndClearOutboxStagedPaths()
        sessionStagedPaths.clear()
        resizedVariantPaths.clear()
        pendingOverLimitImages.clear()
        compressibleImageRecords.clear()
        variantPathToOriginalPath.clear()
        ComposeAttachmentStaging.clearActivePaths(sessionId)
        withContext(ioDispatcher) {
            ComposeAttachmentStaging.deleteManagedFiles(pathsToDelete, attachmentCacheDir)
            deleteOutboxStagedFiles(outboxPathsToDelete)
            deletePartialStagingFiles(imageVariantPathsToDelete)
        }
    }

    private fun buildDraft(
        state: ComposeUiState,
        accountId: String,
    ): Draft =
        buildDraftPayload(
            accountId = accountId,
            from = state.selectedFrom,
            replyTo = state.replyTo,
            to = state.to,
            cc = state.cc,
            bcc = state.bcc,
            subject = state.subject,
            body = state.body,
            signature = state.signature,
            signaturePlacement = state.signaturePlacement,
            includeSentFromFooter = state.includeSentFromFooter,
            quotedText = state.quotedText,
            inReplyToEmailId = state.inReplyToEmailId,
            draftEmailId = state.draftEmailId,
            attachments = pruneOrphanedInlineAttachments(state.attachments, state.blocks),
            followUpAt = state.followUpAtMillis,
            blocks = state.blocks,
        )

    private fun buildLocalFallbackSnapshot(
        state: ComposeUiState,
        accountId: String,
        localDraftId: String,
    ): LocalFallbackDraft =
        LocalFallbackDraft(
            id = localDraftId,
            accountId = accountId,
            from = state.selectedFrom?.let(SerializableAddress::from),
            replyTo = state.replyTo?.let(SerializableAddress::from),
            to = state.to.map(SerializableAddress::from),
            cc = state.cc.map(SerializableAddress::from),
            bcc = state.bcc.map(SerializableAddress::from),
            toInput = state.toInput,
            ccInput = state.ccInput,
            bccInput = state.bccInput,
            subject = state.subject,
            body = state.body,
            blocks = state.blocks.mapNotNull(SerializableComposeBlock::from),
            signature = state.signature,
            signaturePlacement = state.signaturePlacement,
            includeSentFromFooter = state.includeSentFromFooter,
            quotedText = state.quotedText,
            inReplyToEmailId = state.inReplyToEmailId,
            draftEmailId = state.draftEmailId,
            attachments = pruneOrphanedInlineAttachments(state.attachments, state.blocks).map(SerializableAttachment::from),
            mode = state.mode.name,
            followUpAtMillis = state.followUpAtMillis,
            updatedAtMs = System.currentTimeMillis(),
        )

    private suspend fun buildUiStateFromLocalFallback(
        fallback: LocalFallbackDraft,
        accounts: List<Account>,
        settings: top.xihale.puremail.data.UserSettings,
    ): ComposeUiState {
        val chosenAccount =
            accounts.firstOrNull { it.id == fallback.accountId }
                ?: accounts.firstOrNull { it.id == settings.defaultAccountId }
                ?: accounts.firstOrNull()
        val accountId = chosenAccount?.id ?: fallback.accountId
        val baseIdentities = buildFromIdentities(chosenAccount, settings)
        val restoredFrom = fallback.from?.toAddress()
        val selectedFrom =
            restoredFrom?.let { target ->
                baseIdentities.firstOrNull { it.email.equals(target.email, ignoreCase = true) } ?: target
            } ?: baseIdentities.firstOrNull()
        val fromIdentities =
            if (selectedFrom != null && baseIdentities.none { it.email.equals(selectedFrom.email, ignoreCase = true) }) {
                listOf(selectedFrom) + baseIdentities
            } else {
                baseIdentities
            }
        val toList = fallback.to.map { it.toAddress() }
        val ccList = fallback.cc.map { it.toAddress() }
        val bccList = fallback.bcc.map { it.toAddress() }
        val rawAttachments = fallback.attachments.map { it.toOutgoingAttachment() }
        val (presentAttachments, missingAttachments) =
            withContext(ioDispatcher) {
                rawAttachments.partition { isAttachmentFilePresent(it.path) }
            }
        val missingNames = missingAttachments.map { it.filename }.distinct()
        val missingError = buildMissingAttachmentError(missingNames)
        syncActiveStagedPaths(presentAttachments)
        val presentAttachmentSizes = resolveAttachmentSizesOnIo(presentAttachments)
        val resolvedMode = runCatching { ComposeMode.valueOf(fallback.mode) }.getOrDefault(ComposeMode.EDIT_DRAFT)
        val restoredBlocks =
            if (fallback.blocks.isNotEmpty()) {
                val presentPaths = presentAttachments.map { it.path }.toSet()
                val validBlocks =
                    fallback.blocks.mapNotNull { it.toComposeBlock() }.filter { block ->
                        block !is ComposeBlock.InlineImage || block.path in presentPaths
                    }
                normalizeComposeBlocks(validBlocks)
            } else {
                listOf(
                    ComposeBlock.Text(
                        id = INITIAL_TEXT_BLOCK_ID,
                        value = TextFieldValue(text = fallback.body, selection = TextRange(fallback.body.length)),
                    ),
                )
            }
        val restoredActiveTextBlock = restoredBlocks.filterIsInstance<ComposeBlock.Text>().first()
        return _uiState.value.copy(
            mode = resolvedMode,
            accounts = accounts,
            selectedAccountId = accountId,
            availableFromIdentities = fromIdentities,
            selectedFrom = selectedFrom,
            replyTo = fallback.replyTo?.toAddress() ?: resolveReplyToAddress(resolveIdentityProfile(chosenAccount, selectedFrom, settings)),
            to = toList,
            cc = ccList,
            bcc = bccList,
            toInput = fallback.toInput,
            ccInput = fallback.ccInput,
            bccInput = fallback.bccInput,
            showCcBcc = ccList.isNotEmpty() || bccList.isNotEmpty() || fallback.ccInput.isNotBlank() || fallback.bccInput.isNotBlank(),
            subject = fallback.subject,
            body = blocksToBodyText(restoredBlocks),
            bodyValue = restoredActiveTextBlock.value,
            blocks = restoredBlocks,
            activeTextBlockId = restoredActiveBlockId(restoredActiveTextBlock),
            signature = fallback.signature,
            signaturePlacement = fallback.signaturePlacement,
            includeSentFromFooter = fallback.includeSentFromFooter,
            quotedText = fallback.quotedText,
            attachments = presentAttachments,
            attachmentSizes = presentAttachmentSizes,
            missingAttachmentNames = missingNames,
            inReplyToEmailId = fallback.inReplyToEmailId,
            draftEmailId = fallback.draftEmailId,
            localDraftId = fallback.id,
            followUpAtMillis = fallback.followUpAtMillis,
            draftSaveStatus = DraftSaveStatus.SAVED_LOCALLY,
            hasUnsavedChanges = false,
            error = missingError?.message,
            errorResId = missingError?.resId,
            errorArg = missingError?.arg,
            status = ComposeStatus.Editing,
        )
    }

    private fun buildFromIdentities(
        account: Account?,
        settings: top.xihale.puremail.data.UserSettings,
    ): List<Address> {
        if (account == null) return emptyList()
        return settings
            .resolveAllIdentities(
                accountId = account.id,
                accountEmail = account.email,
                accountDisplayName = account.displayName,
            ).map { identity ->
                Address(
                    name = identity.name.takeIf { it.isNotBlank() },
                    email = identity.email,
                )
            }.distinctBy { it.email.lowercase() }
    }

    private fun resolveIdentityProfile(
        account: Account?,
        from: Address?,
        settings: top.xihale.puremail.data.UserSettings,
    ): AccountIdentity? =
        account?.let {
            settings.resolveIdentityForEmail(
                accountId = it.id,
                accountEmail = it.email,
                accountDisplayName = it.displayName,
                fromEmail = from?.email,
            )
        }

    private fun resolveReplyToAddress(identity: AccountIdentity?): Address? =
        identity
            ?.replyTo
            ?.trim()
            ?.takeIf { isValidEmailAddress(it) }
            ?.let { Address(name = null, email = it) }

    private data class HydratedDraftContent(
        val body: String,
        val blocks: List<ComposeBlock>? = null,
        val inlineAttachments: List<OutgoingAttachment> = emptyList(),
        val inlineSizes: Map<String, Long> = emptyMap(),
        val signature: String = "",
        val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
        val includeSentFromFooter: Boolean = false,
        val quotedText: String? = null,
    )

    private suspend fun hydrateDraftContent(
        html: String?,
        plainText: String?,
        existingAttachments: List<OutgoingAttachment>,
    ): HydratedDraftContent {
        val nonBlankHtml = html?.takeIf { it.isNotBlank() }
        val parsed =
            if (nonBlankHtml != null) {
                val htmlParsed = ComposeRichText.parseDraftHtml(nonBlankHtml)
                val htmlHasContent =
                    htmlParsed.bodyMarkdown.isNotBlank() ||
                        htmlParsed.blocks.any { it is ParsedDraftBlock.InlineImage } ||
                        htmlParsed.signature.isNotBlank() ||
                        htmlParsed.includeSentFromFooter ||
                        !htmlParsed.quotedText.isNullOrBlank()
                if (htmlHasContent) {
                    htmlParsed
                } else {
                    ComposeRichText.parseDraftPlainText(plainText.orEmpty())
                }
            } else {
                ComposeRichText.parseDraftPlainText(plainText.orEmpty())
            }
        var blocks: List<ComposeBlock>? = null
        var inlineAttachments: List<OutgoingAttachment> = emptyList()
        var inlineSizes: Map<String, Long> = emptyMap()
        if (parsed.blocks.any { it is ParsedDraftBlock.InlineImage }) {
            val materialized =
                materializeParsedDraftBlocks(
                    parsedBlocks = parsed.blocks,
                    existingAttachments = existingAttachments,
                )
            blocks = materialized.blocks
            inlineAttachments = materialized.inlineAttachments
            inlineSizes = materialized.inlineSizes
        }
        return HydratedDraftContent(
            body = parsed.bodyMarkdown,
            blocks = blocks,
            inlineAttachments = inlineAttachments,
            inlineSizes = inlineSizes,
            signature = parsed.signature,
            signaturePlacement = parsed.signaturePlacement,
            includeSentFromFooter = parsed.includeSentFromFooter,
            quotedText = parsed.quotedText,
        )
    }

    private fun resolveSignatureForIdentitySwitch(
        current: ComposeUiState,
        identity: AccountIdentity?,
    ): String =
        resolveSignatureForMode(
            identity = identity,
            mode = current.mode,
            inReplyToEmailId = current.inReplyToEmailId,
            quotedText = current.quotedText,
        )

    private fun resolveSignatureForMode(
        identity: AccountIdentity?,
        mode: ComposeMode,
        inReplyToEmailId: String? = null,
        quotedText: String? = null,
    ): String {
        if (identity == null) return ""
        val isReplyOrForward =
            mode == ComposeMode.REPLY ||
                mode == ComposeMode.REPLY_ALL ||
                mode == ComposeMode.FORWARD ||
                mode == ComposeMode.FORWARD_AS_ATTACHMENT ||
                inReplyToEmailId != null ||
                !quotedText.isNullOrBlank()
        if (isReplyOrForward && !identity.includeSignatureOnReplies) {
            return ""
        }
        return identity.signature
    }

    private data class ErrorInfo(
        val message: String,
        @StringRes val resId: Int? = null,
        val arg: String? = null,
    )

    private fun buildAttachmentError(
        rejectedOversized: List<String>,
        unreadableFilenames: List<String>,
    ): ErrorInfo? =
        when {
            rejectedOversized.size == 1 -> {
                ErrorInfo(
                    message = "Skipped ${rejectedOversized.first()}. Attachments cannot exceed 25 MB total.",
                    resId = R.string.compose_error_attachment_too_large,
                    arg = rejectedOversized.first(),
                )
            }

            rejectedOversized.size > 1 -> {
                ErrorInfo(
                    message = "Skipped ${rejectedOversized.size} files. Attachments cannot exceed 25 MB total.",
                    resId = R.string.compose_error_attachments_too_large_multiple,
                    arg = rejectedOversized.size.toString(),
                )
            }

            unreadableFilenames.size == 1 -> {
                ErrorInfo(
                    message = "Couldn't attach ${unreadableFilenames.first()}. The file could not be read.",
                    resId = R.string.compose_error_attachment_unreadable,
                    arg = unreadableFilenames.first(),
                )
            }

            unreadableFilenames.size > 1 -> {
                ErrorInfo(
                    message = "Couldn't attach ${unreadableFilenames.size} files. Some files could not be read.",
                    resId = R.string.compose_error_attachments_unreadable_multiple,
                    arg = unreadableFilenames.size.toString(),
                )
            }

            else -> {
                null
            }
        }

    private fun buildDraftAttachmentLoadError(failedCount: Int): ErrorInfo =
        if (failedCount <= 1) {
            ErrorInfo(
                message = "1 attachment could not be loaded for this draft. Autosave is paused to protect the server copy.",
                resId = R.string.compose_error_draft_attachment_failed_one,
            )
        } else {
            ErrorInfo(
                message = "$failedCount attachments could not be loaded for this draft. Autosave is paused to protect the server copy.",
                resId = R.string.compose_error_draft_attachment_failed_many,
                arg = failedCount.toString(),
            )
        }

    private fun buildMissingAttachmentError(missingFilenames: List<String>): ErrorInfo? =
        when {
            missingFilenames.size == 1 -> {
                ErrorInfo(
                    message = "Couldn't restore attachment ${missingFilenames.first()}. Autosave is paused—re-attach the file to continue.",
                    resId = R.string.compose_error_missing_attachment_restored,
                    arg = missingFilenames.first(),
                )
            }

            missingFilenames.size > 1 -> {
                ErrorInfo(
                    message = "Couldn't restore ${missingFilenames.size} attachments. Autosave is paused—re-attach the missing files to continue.",
                    resId = R.string.compose_error_missing_attachments_restored_multiple,
                    arg = missingFilenames.size.toString(),
                )
            }

            else -> {
                null
            }
        }

    private fun friendlyError(
        error: Throwable,
        @StringRes fallbackResId: Int,
        fallback: String,
    ): ErrorInfo {
        Log.w(TAG, "Compose action failed: ${error.message}", error)
        val mapped = UserFacingErrorMapper.map(error, fallbackRes = fallbackResId)
        return when (error) {
            is MailCoreException.Auth -> {
                ErrorInfo(
                    message = "Authentication required for this account.",
                    resId = R.string.compose_error_auth_required,
                )
            }

            else -> {
                ErrorInfo(
                    message = fallback,
                    resId = mapped.messageRes,
                    arg = mapped.formatArgs.firstOrNull()?.toString(),
                )
            }
        }
    }

    companion object {
        private const val TAG = "ComposeViewModel"
        const val DEFAULT_AUTOSAVE_DEBOUNCE_MS = 1_800L
        internal const val STAGING_PROGRESS_THROTTLE_MS = 100L
        internal const val MAX_CONCURRENT_STAGING_TASKS = 2
        internal const val MAX_CONCURRENT_IMAGE_COMPRESSION_TASKS = 2
        private val ATTACHMENT_LIMIT_ERROR_RES_IDS =
            setOf(
                R.string.error_attachments_too_large,
                R.string.compose_error_attachment_too_large,
                R.string.compose_error_attachments_too_large_multiple,
            )
        private val MISSING_ATTACHMENT_ERROR_RES_IDS =
            setOf(
                R.string.compose_error_draft_attachment_failed_one,
                R.string.compose_error_draft_attachment_failed_many,
                R.string.compose_error_missing_attachment_restored,
                R.string.compose_error_missing_attachments_restored_multiple,
            )

        private const val KEY_HAS_SAVED_STATE = "compose_has_saved_state"
        private const val KEY_ACCOUNT_ID = "compose_account_id"
        private const val KEY_FROM = "compose_from"
        private const val KEY_REPLY_TO = "compose_reply_to"
        private const val KEY_TO = "compose_to"
        private const val KEY_CC = "compose_cc"
        private const val KEY_BCC = "compose_bcc"
        private const val KEY_TO_INPUT = "compose_to_input"
        private const val KEY_CC_INPUT = "compose_cc_input"
        private const val KEY_BCC_INPUT = "compose_bcc_input"
        private const val KEY_SHOW_CC_BCC = "compose_show_cc_bcc"
        private const val KEY_SUBJECT = "compose_subject"
        private const val KEY_BODY = "compose_body"
        internal const val KEY_BLOCKS = "compose_blocks"
        private const val KEY_DRAFT_EMAIL_ID = "compose_draft_email_id"
        internal const val KEY_LOCAL_DRAFT_ID = "compose_local_draft_id"
        private const val KEY_OUTBOX_OP_ID = "compose_outbox_op_id"
        private const val KEY_FOLLOW_UP_AT_MILLIS = "compose_follow_up_at_millis"
        private const val KEY_IN_REPLY_TO_EMAIL_ID = "compose_in_reply_to_email_id"
        private const val KEY_QUOTED_TEXT = "compose_quoted_text"
        private const val KEY_SIGNATURE = "compose_signature"
        private const val KEY_SIGNATURE_PLACEMENT = "compose_signature_placement"
        private const val KEY_INCLUDE_SENT_FROM_FOOTER = "compose_include_sent_from_footer"
        private const val KEY_HAS_UNSAVED_CHANGES = "compose_has_unsaved_changes"
        internal const val KEY_ATTACHMENTS = "compose_attachments"
        internal const val KEY_MISSING_ATTACHMENTS = "compose_missing_attachments"

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            initialParams: ComposeInitialParams = ComposeInitialParams(),
            attachmentCacheDir: File? = null,
            deviceContactsRepository: DeviceContactsRepository = NoOpDeviceContactsRepository,
            is24HourSystem: Boolean = true,
            ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
            attachmentUriReader: ComposeAttachmentUriReader = NoOpComposeAttachmentUriReader,
            quoteStrings: ComposeQuoteStrings = ComposeQuoteStrings(),
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    ComposeViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        initialParams = initialParams,
                        savedStateHandle = createSavedStateHandle(),
                        attachmentCacheDir = attachmentCacheDir,
                        deviceContactsRepository = deviceContactsRepository,
                        is24HourSystem = is24HourSystem,
                        ioDispatcher = ioDispatcher,
                        attachmentUriReader = attachmentUriReader,
                        quoteStrings = quoteStrings,
                    )
                }
            }
    }
}

@Serializable
private data class PersistedAttachment(
    val path: String,
    val filename: String,
    val mimeType: String,
    val contentId: String? = null,
    val isInline: Boolean = false,
)

private const val INITIAL_TEXT_BLOCK_ID = "initial-text-block"

private fun restoredActiveBlockId(block: ComposeBlock.Text): String = block.id

private fun blocksToBodyText(blocks: List<ComposeBlock>): String {
    val textBlocks = blocks.filterIsInstance<ComposeBlock.Text>()
    if (textBlocks.size == 1) return textBlocks[0].value.text
    return textBlocks.map { it.value.text }.filter { it.isNotEmpty() }.joinToString("\n\n")
}

private val attachmentMetadataJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

private fun encodePersistedAttachments(attachments: List<OutgoingAttachment>): String =
    attachmentMetadataJson.encodeToString(
        attachments.map {
            PersistedAttachment(
                path = it.path,
                filename = it.filename,
                mimeType = it.mimeType,
                contentId = it.contentId,
                isInline = it.isInline,
            )
        },
    )

private fun decodePersistedAttachments(raw: String?): List<OutgoingAttachment> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        attachmentMetadataJson
            .decodeFromString<List<PersistedAttachment>>(raw)
            .map {
                OutgoingAttachment(
                    path = it.path,
                    filename = it.filename,
                    mimeType = it.mimeType,
                    contentId = it.contentId,
                    isInline = it.isInline,
                )
            }
    }.getOrDefault(emptyList())
}

private fun encodePersistedBlocks(blocks: List<ComposeBlock>): String = attachmentMetadataJson.encodeToString(blocks.map(SerializableComposeBlock::from))

private fun decodePersistedBlocks(raw: String?): List<ComposeBlock> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        attachmentMetadataJson
            .decodeFromString<List<SerializableComposeBlock>>(raw)
            .mapNotNull { it.toComposeBlock() }
    }.getOrDefault(emptyList())
}

internal fun sanitizeAttachmentFilename(raw: String?): String {
    val cleaned =
        raw
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            ?.filterNot { it.code < 0x20 }
    return cleaned?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "attachment"
}

private const val FORWARD_ATTACHMENT_MIME_TYPE = "message/rfc822"
private const val FORWARD_ATTACHMENT_FALLBACK_BASENAME = "message"
private const val FORWARD_ATTACHMENT_MAX_BASENAME_CHARS = 60

internal fun buildForwardAttachmentFilename(subject: String?): String {
    val stripped =
        subject
            ?.filterNot { it.code < 0x20 }
            ?.replace(Regex("[/\\\\:*?\"<>|]+"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.trim('.')
            ?.trim()
            .orEmpty()
    val withoutExtension =
        if (stripped.endsWith(".eml", ignoreCase = true)) {
            stripped
                .dropLast(4)
                .trim()
                .trim('.')
                .trim()
        } else {
            stripped
        }
    val truncated =
        withoutExtension
            .take(FORWARD_ATTACHMENT_MAX_BASENAME_CHARS)
            .trim()
            .trim('.')
            .trim()
    val baseName =
        truncated.takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: FORWARD_ATTACHMENT_FALLBACK_BASENAME
    return sanitizeAttachmentFilename("$baseName.eml")
}

private fun isAttachmentFilePresent(path: String): Boolean =
    runCatching {
        val file = File(path)
        file.exists() && file.isFile
    }.getOrDefault(false)

private fun resolveAttachmentSize(path: String): Long =
    runCatching {
        val file = File(path)
        if (file.isFile) file.length().coerceAtLeast(0L) else 0L
    }.getOrDefault(0L)

private fun resolveAttachmentSizes(
    attachments: List<OutgoingAttachment>,
    knownSizes: Map<String, Long> = emptyMap(),
): Map<String, Long> =
    attachments.associate { attachment ->
        attachment.path to (knownSizes[attachment.path]?.coerceAtLeast(0L) ?: resolveAttachmentSize(attachment.path))
    }

private fun formatAddressForStorage(address: Address): String = address.name?.takeIf { it.isNotBlank() }?.let { "$it <${address.email}>" } ?: address.email

private fun extractPlainBodyText(body: top.xihale.puremail.core.RenderedBody?): String =
    body?.text?.takeIf { it.isNotBlank() }
        ?: body
            ?.html
            ?.let {
                HtmlPlainText.stripToPlainText(
                    rawHtml = it,
                    inlineTagReplacement = "",
                    blockTagMode = HtmlPlainText.BlockTagMode.OPEN_AND_CLOSE,
                )
            }.orEmpty()

internal data class ParsedMailto(
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
)

internal fun parseMailtoUri(uri: String): ParsedMailto {
    if (!uri.startsWith("mailto:", ignoreCase = true)) return ParsedMailto()
    val withoutScheme = uri.substring(7)
    val parts = withoutScheme.split("?", limit = 2)
    val toPart = decodeUrlPart(parts[0])
    val to =
        toPart
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()

    val cc = mutableListOf<String>()
    val bcc = mutableListOf<String>()
    var subject = ""
    var body = ""

    if (parts.size == 2) {
        parts[1].split("&").forEach { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2) {
                val key = decodeUrlPart(kv[0]).trim().lowercase()
                val value = decodeUrlPart(kv[1])
                when (key) {
                    "to" -> to += value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    "cc" -> cc += value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    "bcc" -> bcc += value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    "subject" -> subject = value
                    "body" -> body = value
                }
            }
        }
    }
    return ParsedMailto(to = to, cc = cc, bcc = bcc, subject = subject, body = body)
}

private fun decodeUrlPart(raw: String): String {
    if ('%' !in raw) return raw
    val result = StringBuilder(raw.length)
    val byteBuffer = ByteArrayOutputStream()
    var index = 0
    while (index < raw.length) {
        val ch = raw[index]
        if (ch == '%' && index + 2 < raw.length) {
            val high = hexDigitValue(raw[index + 1])
            val low = hexDigitValue(raw[index + 2])
            if (high >= 0 && low >= 0) {
                byteBuffer.write((high shl 4) or low)
                index += 3
                continue
            }
        }
        if (byteBuffer.size() > 0) {
            result.append(String(byteBuffer.toByteArray(), Charsets.UTF_8))
            byteBuffer.reset()
        }
        result.append(ch)
        index += 1
    }
    if (byteBuffer.size() > 0) {
        result.append(String(byteBuffer.toByteArray(), Charsets.UTF_8))
    }
    return result.toString()
}

private fun hexDigitValue(ch: Char): Int =
    when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

internal fun parseAddress(raw: String): Address? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val angleStart = trimmed.indexOf('<')
    val angleEnd = trimmed.indexOf('>')
    if (angleStart >= 0 && angleEnd > angleStart) {
        val name =
            trimmed
                .substring(0, angleStart)
                .trim()
                .trim('"')
                .takeIf { it.isNotEmpty() }
        val email = trimmed.substring(angleStart + 1, angleEnd).trim()
        return if (isValidEmailAddress(email)) Address(name = name, email = email) else null
    }
    return if (isValidEmailAddress(trimmed)) Address(name = null, email = trimmed) else null
}

internal fun formatAddressForPrefill(address: Address): String {
    val name = address.name?.trim()?.takeIf { it.isNotEmpty() }
    return if (name != null) "$name <${address.email}>" else address.email
}

private fun prefixSubject(
    subject: String,
    prefix: String,
): String {
    val trimmed = subject.trim()
    return if (trimmed.startsWith(prefix, ignoreCase = true)) trimmed else "$prefix $trimmed".trim()
}

private fun buildQuotedBlock(
    email: EmailSummary,
    originalText: String,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
    quoteStrings: ComposeQuoteStrings = ComposeQuoteStrings(),
): String {
    val sender =
        email.from.firstOrNull()?.let { addr ->
            addr.name?.takeIf { it.isNotBlank() }?.let { "$it <${addr.email}>" } ?: addr.email
        } ?: quoteStrings.unknownSender
    val attribution =
        if (email.receivedAt > 0.0 && email.receivedAt.isFinite()) {
            val date =
                formatFullDateTime(
                    epochMillis = email.receivedAt,
                    timeFormat = timeFormat,
                    is24HourSystem = is24HourSystem,
                )
            quoteStrings.formatAttributionWithDate(date, sender)
        } else {
            quoteStrings.formatAttributionEarlier(sender)
        }
    val quotedLines = originalText.lines().joinToString("\n") { "> $it" }
    return "$attribution\n$quotedLines"
}

private fun buildForwardedBlock(
    email: EmailSummary,
    originalText: String,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean,
): String {
    val sender = email.from.joinToString(", ", transform = ::formatAddressForStorage)
    val date =
        if (email.receivedAt > 0.0 && email.receivedAt.isFinite()) {
            formatFullDateTime(
                epochMillis = email.receivedAt,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
            )
        } else {
            ""
        }
    val subject = email.subject.orEmpty()
    val to = email.to.joinToString(", ", transform = ::formatAddressForStorage)
    return buildString {
        append("---------- Forwarded message ---------\n")
        if (sender.isNotBlank()) append("From: $sender\n")
        if (date.isNotBlank()) append("Date: $date\n")
        if (subject.isNotBlank()) append("Subject: $subject\n")
        if (to.isNotBlank()) append("To: $to\n")
        append("\n")
        append(originalText)
    }
}
