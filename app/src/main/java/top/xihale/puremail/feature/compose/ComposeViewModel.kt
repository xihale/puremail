package top.xihale.puremail.feature.compose

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.navigation.RouteLaunchState
import top.xihale.puremail.util.isValidEmailAddress
import top.xihale.puremail.util.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URLDecoder

enum class ComposeMode {
    NEW,
    REPLY,
    REPLY_ALL,
    FORWARD,
}

enum class RecipientField {
    TO,
    CC,
    BCC,
}

data class ComposeInitialParams(
    val mode: ComposeMode = ComposeMode.NEW,
    val accountId: String? = null,
    val replyToEmailId: String? = null,
    val threadId: String? = null,
    val mailboxId: String? = null,
    val prefillTo: List<String> = emptyList(),
    val prefillCc: List<String> = emptyList(),
    val prefillBcc: List<String> = emptyList(),
    val prefillSubject: String = "",
    val prefillBody: String = "",
    val mailtoUri: String? = null,
    val sharedAttachments: List<OutgoingAttachment> = emptyList(),
    val prefillQuotedText: String? = null,
    val prefillFromEmail: String? = null,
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
}

@Immutable
data class ComposeUiState(
    val mode: ComposeMode = ComposeMode.NEW,
    val accounts: List<Account> = emptyList(),
    val selectedAccountId: String? = null,
    val availableFromIdentities: List<Address> = emptyList(),
    val selectedFrom: Address? = null,
    val to: List<Address> = emptyList(),
    val cc: List<Address> = emptyList(),
    val bcc: List<Address> = emptyList(),
    val toInput: String = "",
    val ccInput: String = "",
    val bccInput: String = "",
    val activeRecipientField: RecipientField = RecipientField.TO,
    val showCcBcc: Boolean = false,
    val suggestions: List<Address> = emptyList(),
    val subject: String = "",
    val body: String = "",
    val bodyValue: TextFieldValue = TextFieldValue(""),
    val signature: String = "",
    val includeSentFromFooter: Boolean = false,
    val quotedText: String? = null,
    val attachments: List<OutgoingAttachment> = emptyList(),
    val inReplyToEmailId: String? = null,
    val canUndoBody: Boolean = false,
    val status: ComposeStatus = ComposeStatus.Editing,
    val error: String? = null,
    @StringRes val errorResId: Int? = null,
    val errorArg: String? = null,
    val hasUnsavedChanges: Boolean = false,
) {
    val isLoading: Boolean get() = status is ComposeStatus.Loading
    val isSending: Boolean get() = status is ComposeStatus.Sending
    val isSavingDraft: Boolean get() = status is ComposeStatus.SavingDraft
    val isSubmitting: Boolean get() = status is ComposeStatus.Sending || status is ComposeStatus.SavingDraft
    val sentSuccess: Boolean get() = status is ComposeStatus.Sent || status is ComposeStatus.Queued
    val draftSaved: Boolean get() = status is ComposeStatus.DraftSaved

    /**
     * Returns true whenever the user has entered or modified any draft content that would be
     * lost by leaving Compose without saving.
     */
    val shouldConfirmDiscard: Boolean
        get() = hasUnsavedChanges ||
            attachments.isNotEmpty() ||
            toInput.isNotBlank() ||
            ccInput.isNotBlank() ||
            bccInput.isNotBlank()
}

class ComposeViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val initialParams: ComposeInitialParams = ComposeInitialParams(),
    private val operationScope: CoroutineScope = mailRepository.applicationScope,
    private val onUndoSend: (ComposeInitialParams) -> Unit = { params ->
        RouteLaunchState.pendingUndoSendReopen.value = params
    },
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ComposeUiState(
            mode = initialParams.mode,
            attachments = initialParams.sharedAttachments,
        ),
    )
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()
    val accountAvatars: StateFlow<Map<String, String>> = mailRepository.accountAvatars

    private val bodyHistory = ArrayDeque<TextFieldValue>()
    private var suggestionJob: Job? = null

    init {
        initialize()
    }

    private fun initialize() {
        viewModelScope.launch {
            _uiState.update { it.copy(status = ComposeStatus.Loading) }

            if (mailRepository.accounts.value.isEmpty()) {
                runSuspendCatching { mailRepository.refreshAccountsAndMailboxes() }
            }
            val accounts = mailRepository.accounts.value
            val settings = settingsRepository.settings.value

            // Determine initial account
            var chosenAccount = accounts.firstOrNull { it.id == initialParams.accountId }
                ?: accounts.firstOrNull { it.id == settings.defaultAccountId }
                ?: accounts.firstOrNull()

            // Parse mailto: URI if provided
            val parsedMailto = initialParams.mailtoUri?.let(::parseMailtoUri)

            var toList = (initialParams.prefillTo + parsedMailto?.to.orEmpty())
                .mapNotNull(::parseAddress)
                .distinctBy { it.email.lowercase() }
            var ccList = (initialParams.prefillCc + parsedMailto?.cc.orEmpty())
                .mapNotNull(::parseAddress)
                .distinctBy { it.email.lowercase() }
            var bccList = (initialParams.prefillBcc + parsedMailto?.bcc.orEmpty())
                .mapNotNull(::parseAddress)
                .distinctBy { it.email.lowercase() }
            var subject = initialParams.prefillSubject.ifBlank { parsedMailto?.subject.orEmpty() }
            var body = initialParams.prefillBody.ifBlank { parsedMailto?.body.orEmpty() }
            var quotedText: String? = initialParams.prefillQuotedText
            var inReplyToId: String? = if (initialParams.restoreExactPrefill) initialParams.replyToEmailId else null

            // Load reference email for Reply / ReplyAll / Forward / Draft unless restoring an exact Undo Send snapshot.
            val refEmailId = initialParams.replyToEmailId
            if (!initialParams.restoreExactPrefill && refEmailId != null && initialParams.mode != ComposeMode.NEW) {
                val refEmail = findReferenceEmail(
                    emailId = refEmailId,
                    threadId = initialParams.threadId,
                    mailboxId = initialParams.mailboxId,
                )
                val refBody = runSuspendCatching { mailRepository.body(refEmailId) }.getOrNull()

                if (refEmail != null) {
                    chosenAccount = accounts.firstOrNull { it.id == refEmail.accountId } ?: chosenAccount
                    val selfEmail = chosenAccount?.email?.lowercase()

                    when (initialParams.mode) {
                        ComposeMode.REPLY -> {
                            inReplyToId = refEmail.id
                            toList = (refEmail.replyTo.ifEmpty { refEmail.from })
                                .distinctBy { it.email.lowercase() }
                            subject = prefixSubject(refEmail.subject.orEmpty(), "Re:")
                            quotedText = buildQuotedBlock(refEmail, refBody?.text.orEmpty())
                        }
                        ComposeMode.REPLY_ALL -> {
                            inReplyToId = refEmail.id
                            val primaryTo = refEmail.replyTo.ifEmpty { refEmail.from }
                            toList = primaryTo.distinctBy { it.email.lowercase() }
                            val toEmails = toList.map { it.email.lowercase() }.toSet()
                            ccList = (refEmail.to + refEmail.cc)
                                .filter { addr ->
                                    val lower = addr.email.lowercase()
                                    lower != selfEmail && lower !in toEmails
                                }
                                .distinctBy { it.email.lowercase() }
                            subject = prefixSubject(refEmail.subject.orEmpty(), "Re:")
                            quotedText = buildQuotedBlock(refEmail, refBody?.text.orEmpty())
                        }
                        ComposeMode.FORWARD -> {
                            toList = emptyList()
                            ccList = emptyList()
                            subject = prefixSubject(refEmail.subject.orEmpty(), "Fwd:")
                            quotedText = buildForwardedBlock(refEmail, refBody?.text.orEmpty())
                        }
                        ComposeMode.NEW -> Unit
                    }
                }
            }

            val accountId = chosenAccount?.id
            val fromIdentities = buildFromIdentities(chosenAccount, settings)
            val selectedFrom = initialParams.prefillFromEmail
                ?.let { email -> fromIdentities.firstOrNull { it.email.equals(email, ignoreCase = true) } }
                ?: fromIdentities.firstOrNull()
            val signature = accountId?.let { settings.signatures[it].orEmpty() }.orEmpty()

            _uiState.update {
                it.copy(
                    accounts = accounts,
                    selectedAccountId = accountId,
                    availableFromIdentities = fromIdentities,
                    selectedFrom = selectedFrom,
                    to = toList,
                    cc = ccList,
                    bcc = bccList,
                    showCcBcc = ccList.isNotEmpty() || bccList.isNotEmpty(),
                    subject = subject,
                    body = body,
                    bodyValue = TextFieldValue(text = body, selection = TextRange(body.length)),
                    signature = signature,
                    includeSentFromFooter = settings.sentFromFooter,
                    quotedText = quotedText,
                    inReplyToEmailId = inReplyToId,
                    hasUnsavedChanges = initialParams.restoreExactPrefill,
                    status = ComposeStatus.Editing,
                )
            }
        }
    }

    private suspend fun findReferenceEmail(
        emailId: String,
        threadId: String?,
        mailboxId: String?,
    ): EmailSummary? {
        if (threadId != null) {
            val emails = runSuspendCatching { mailRepository.threadEmails(threadId, mailboxId) }
                .getOrDefault(emptyList())
            return emails.firstOrNull { it.id == emailId } ?: emails.lastOrNull()
        }
        return null
    }

    fun selectAccount(accountId: String) {
        val account = _uiState.value.accounts.firstOrNull { it.id == accountId } ?: return
        val settings = settingsRepository.settings.value
        val identities = buildFromIdentities(account, settings)
        val signature = settings.signatures[account.id].orEmpty()
        _uiState.update {
            it.copy(
                selectedAccountId = account.id,
                availableFromIdentities = identities,
                selectedFrom = identities.firstOrNull(),
                signature = signature,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
    }

    fun selectFromIdentity(address: Address) {
        _uiState.update { it.copy(selectedFrom = address, error = null, errorResId = null, errorArg = null) }
    }

    fun setShowCcBcc(show: Boolean) {
        _uiState.update { it.copy(showCcBcc = show) }
    }

    fun updateRecipientInput(field: RecipientField, value: String) {
        // Auto-commit when user types comma, semicolon, or newline
        if (value.endsWith(",") || value.endsWith(";") || value.endsWith("\n")) {
            val token = value.dropLast(1).trim()
            if (token.isNotEmpty()) {
                addRecipientToken(field, token)
            } else {
                setFieldInput(field, "")
            }
            return
        }

        setFieldInput(field, value)
        _uiState.update { it.copy(activeRecipientField = field, error = null, errorResId = null, errorArg = null) }
        querySuggestions(value.trim())
    }

    fun commitRecipientInput(field: RecipientField): Boolean {
        val raw = when (field) {
            RecipientField.TO -> _uiState.value.toInput
            RecipientField.CC -> _uiState.value.ccInput
            RecipientField.BCC -> _uiState.value.bccInput
        }.trim()
        if (raw.isEmpty()) return true
        return addRecipientToken(field, raw)
    }

    fun selectSuggestion(address: Address) {
        val field = _uiState.value.activeRecipientField
        addRecipient(field, address)
        setFieldInput(field, "")
        _uiState.update { it.copy(suggestions = emptyList()) }
    }

    fun removeRecipient(field: RecipientField, email: String) {
        _uiState.update { state ->
            when (field) {
                RecipientField.TO -> state.copy(
                    to = state.to.filterNot { it.email.equals(email, ignoreCase = true) },
                    hasUnsavedChanges = true,
                )
                RecipientField.CC -> state.copy(
                    cc = state.cc.filterNot { it.email.equals(email, ignoreCase = true) },
                    hasUnsavedChanges = true,
                )
                RecipientField.BCC -> state.copy(
                    bcc = state.bcc.filterNot { it.email.equals(email, ignoreCase = true) },
                    hasUnsavedChanges = true,
                )
            }
        }
    }

    private fun addRecipientToken(field: RecipientField, token: String): Boolean {
        val parsed = parseAddress(token)
        if (parsed == null) {
            _uiState.update {
                it.copy(
                    error = "Invalid email address: $token",
                    errorResId = R.string.compose_error_invalid_email,
                    errorArg = token,
                )
            }
            return false
        }
        addRecipient(field, parsed)
        setFieldInput(field, "")
        _uiState.update { it.copy(suggestions = emptyList(), error = null, errorResId = null, errorArg = null) }
        return true
    }

    private fun addRecipient(field: RecipientField, address: Address) {
        _uiState.update { state ->
            when (field) {
                RecipientField.TO -> {
                    if (state.to.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(to = state.to + address, hasUnsavedChanges = true)
                    }
                }
                RecipientField.CC -> {
                    if (state.cc.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(cc = state.cc + address, showCcBcc = true, hasUnsavedChanges = true)
                    }
                }
                RecipientField.BCC -> {
                    if (state.bcc.any { it.email.equals(address.email, ignoreCase = true) }) {
                        state
                    } else {
                        state.copy(bcc = state.bcc + address, showCcBcc = true, hasUnsavedChanges = true)
                    }
                }
            }
        }
    }

    private fun setFieldInput(field: RecipientField, value: String) {
        _uiState.update { state ->
            when (field) {
                RecipientField.TO -> state.copy(toInput = value)
                RecipientField.CC -> state.copy(ccInput = value)
                RecipientField.BCC -> state.copy(bccInput = value)
            }
        }
    }

    private fun querySuggestions(query: String) {
        suggestionJob?.cancel()
        if (query.length < 2) {
            _uiState.update { it.copy(suggestions = emptyList()) }
            return
        }
        suggestionJob = viewModelScope.launch {
            delay(150)
            val results = runSuspendCatching { mailRepository.suggestAddresses(query, limit = 6) }
                .getOrDefault(emptyList())
            _uiState.update { it.copy(suggestions = results) }
        }
    }

    fun updateSubject(value: String) {
        _uiState.update { it.copy(subject = value, hasUnsavedChanges = true, error = null, errorResId = null, errorArg = null) }
    }

    fun updateBody(value: String) {
        updateBodyValue(TextFieldValue(text = value, selection = TextRange(value.length)))
    }

    fun updateBodyValue(value: TextFieldValue) {
        val prev = _uiState.value.bodyValue
        val normalized = ComposeRichText.handleBodyEdit(prev, value)
        if (prev.text != normalized.text) {
            pushBodyHistory(prev)
            _uiState.update {
                it.copy(
                    body = normalized.text,
                    bodyValue = normalized,
                    canUndoBody = bodyHistory.isNotEmpty(),
                    hasUnsavedChanges = true,
                    error = null,
                    errorResId = null,
                    errorArg = null,
                )
            }
        } else if (prev.selection != normalized.selection || prev.composition != normalized.composition) {
            _uiState.update { it.copy(bodyValue = normalized) }
        }
    }

    fun applyFormat(action: ComposeFormatAction) {
        val current = _uiState.value.bodyValue
        val formatted = ComposeRichText.applyFormat(current, action)
        if (formatted.text != current.text) {
            pushBodyHistory(current)
        }
        _uiState.update {
            it.copy(
                body = formatted.text,
                bodyValue = formatted,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = it.hasUnsavedChanges || formatted.text != current.text,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
    }

    fun insertLink(label: String, url: String) {
        if (url.isBlank()) return
        val current = _uiState.value.bodyValue
        pushBodyHistory(current)
        val formatted = ComposeRichText.insertLinkWithDetails(current, label, url)
        _uiState.update {
            it.copy(
                body = formatted.text,
                bodyValue = formatted,
                canUndoBody = bodyHistory.isNotEmpty(),
                hasUnsavedChanges = true,
                error = null,
                errorResId = null,
                errorArg = null,
            )
        }
    }

    fun undoBody() {
        val previous = bodyHistory.removeLastOrNull() ?: return
        _uiState.update {
            it.copy(
                body = previous.text,
                bodyValue = previous,
                canUndoBody = bodyHistory.isNotEmpty(),
            )
        }
    }

    private fun pushBodyHistory(snapshot: TextFieldValue) {
        if (bodyHistory.size >= 40) bodyHistory.removeFirst()
        bodyHistory.addLast(snapshot)
    }

    fun addAttachments(newAttachments: List<OutgoingAttachment>) {
        if (newAttachments.isEmpty()) return
        _uiState.update { state ->
            val existingPaths = state.attachments.map { it.path }.toSet()
            val deduped = newAttachments.filterNot { it.path in existingPaths }
            state.copy(
                attachments = state.attachments + deduped,
                hasUnsavedChanges = true,
            )
        }
    }

    fun removeAttachment(path: String) {
        _uiState.update { state ->
            state.copy(
                attachments = state.attachments.filterNot { it.path == path },
                hasUnsavedChanges = true,
            )
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null, errorResId = null, errorArg = null) }
    }

    fun send() {
        if (_uiState.value.isSubmitting || _uiState.value.isLoading) return
        if (!commitPendingInputs()) return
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
            return
        }
        if (state.to.isEmpty() && state.cc.isEmpty() && state.bcc.isEmpty()) {
            _uiState.update {
                it.copy(
                    error = "Add at least one recipient.",
                    errorResId = R.string.compose_error_no_recipient,
                    errorArg = null,
                )
            }
            return
        }

        val draft = buildDraft(state, accountId)
        val undoDelaySeconds = settingsRepository.settings.value.undoSendDelaySeconds
        _uiState.update { it.copy(status = ComposeStatus.Sending, error = null, errorResId = null, errorArg = null) }
        if (undoDelaySeconds > 0) {
            val restoreParams = snapshotToInitialParams(state, accountId)
            operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
                runSuspendCatching {
                    mailRepository.sendWithUndo(
                        draft = draft,
                        holdMs = undoDelaySeconds * 1_000L,
                        onUndo = { onUndoSend(restoreParams) },
                    )
                }
                    .onSuccess {
                        _uiState.update {
                            it.copy(
                                status = ComposeStatus.Sent,
                                hasUnsavedChanges = false,
                            )
                        }
                    }
                    .onFailure { err ->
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
            return
        }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching { mailRepository.send(draft) }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.Queued,
                            hasUnsavedChanges = false,
                        )
                    }
                }
                .onFailure { err ->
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

    private fun snapshotToInitialParams(state: ComposeUiState, accountId: String): ComposeInitialParams =
        ComposeInitialParams(
            mode = state.mode,
            accountId = accountId,
            replyToEmailId = state.inReplyToEmailId ?: initialParams.replyToEmailId,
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
            restoreExactPrefill = true,
        )

    fun saveDraft() {
        if (_uiState.value.isSubmitting || _uiState.value.isLoading) return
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

        val draft = buildDraft(state, accountId)
        _uiState.update { it.copy(status = ComposeStatus.SavingDraft, error = null, errorResId = null, errorArg = null) }
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching { mailRepository.saveDraft(draft) }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            status = ComposeStatus.DraftSaved,
                            hasUnsavedChanges = false,
                        )
                    }
                }
                .onFailure { err ->
                    val info = friendlyError(err, R.string.compose_error_save_draft_failed, "Failed to save draft.")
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

    internal fun commitPendingInputs(): Boolean {
        val toOk = if (_uiState.value.toInput.isNotBlank()) commitRecipientInput(RecipientField.TO) else true
        val ccOk = if (_uiState.value.ccInput.isNotBlank()) commitRecipientInput(RecipientField.CC) else true
        val bccOk = if (_uiState.value.bccInput.isNotBlank()) commitRecipientInput(RecipientField.BCC) else true
        val current = _uiState.value
        return toOk && ccOk && bccOk &&
            current.toInput.isBlank() &&
            current.ccInput.isBlank() &&
            current.bccInput.isBlank()
    }

    private fun buildDraft(state: ComposeUiState, accountId: String): Draft {
        val isRich = ComposeRichText.hasRichFormatting(state.body)
        val plainCore = if (isRich) {
            ComposeRichText.toPlainText(state.body.trimEnd())
        } else {
            state.body.trimEnd()
        }
        val fullBody = buildString {
            append(plainCore)
            if (state.signature.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append("-- \n")
                append(state.signature.trim())
            }
            if (state.includeSentFromFooter) {
                if (isNotEmpty()) append("\n\n")
                append("Sent from PureMail")
            }
            if (!state.quotedText.isNullOrBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(state.quotedText)
            }
        }
        val htmlBody = if (isRich) {
            ComposeRichText.toHtml(
                bodyMarkdown = state.body,
                signature = state.signature,
                includeSentFromFooter = state.includeSentFromFooter,
                quotedText = state.quotedText,
            )
        } else {
            null
        }

        return Draft(
            accountId = accountId,
            to = state.to,
            cc = state.cc,
            bcc = state.bcc,
            subject = state.subject.trim(),
            bodyText = fullBody,
            bodyHtml = htmlBody,
            inReplyToEmailId = state.inReplyToEmailId,
            draftEmailId = null,
            attachments = state.attachments,
            from = state.selectedFrom,
        )
    }

    private fun buildFromIdentities(
        account: Account?,
        settings: top.xihale.puremail.data.UserSettings,
    ): List<Address> {
        if (account == null) return emptyList()
        val displayName = settings.accountNames[account.id]?.takeIf { it.isNotBlank() }
            ?: account.displayName.takeIf { it.isNotBlank() }
        val primary = Address(name = displayName, email = account.email)
        val aliases = settings.identities[account.id].orEmpty().map {
            Address(name = it.name.takeIf { n -> n.isNotBlank() }, email = it.email)
        }
        return (listOf(primary) + aliases).distinctBy { it.email.lowercase() }
    }

    private data class ErrorInfo(
        val message: String,
        @StringRes val resId: Int? = null,
        val arg: String? = null,
    )

    private fun friendlyError(
        error: Throwable,
        @StringRes fallbackResId: Int,
        fallback: String,
    ): ErrorInfo {
        Log.w(TAG, "Compose action failed: ${error.message}", error)
        val mapped = UserFacingErrorMapper.map(error, fallbackRes = fallbackResId)
        return when (error) {
            is MailCoreException.Auth -> ErrorInfo(
                message = "Authentication required for this account.",
                resId = R.string.compose_error_auth_required,
            )
            else -> ErrorInfo(
                message = fallback,
                resId = mapped.messageRes,
                arg = mapped.formatArgs.firstOrNull()?.toString(),
            )
        }
    }

    companion object {
        private const val TAG = "ComposeViewModel"
        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            initialParams: ComposeInitialParams = ComposeInitialParams(),
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ComposeViewModel(mailRepository, settingsRepository, initialParams) as T
            }
        }
    }
}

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
    val to = toPart.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    val cc = mutableListOf<String>()
    val bcc = mutableListOf<String>()
    var subject = ""
    var body = ""

    if (parts.size == 2) {
        parts[1].split("&").forEach { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2) {
                val key = kv[0].lowercase()
                val value = decodeUrlPart(kv[1])
                when (key) {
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

private fun decodeUrlPart(raw: String): String =
    runCatching { URLDecoder.decode(raw, Charsets.UTF_8.name()) }.getOrDefault(raw)

internal fun parseAddress(raw: String): Address? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val angleStart = trimmed.indexOf('<')
    val angleEnd = trimmed.indexOf('>')
    if (angleStart >= 0 && angleEnd > angleStart) {
        val name = trimmed.substring(0, angleStart).trim().trim('"').takeIf { it.isNotEmpty() }
        val email = trimmed.substring(angleStart + 1, angleEnd).trim()
        return if (isValidEmailAddress(email)) Address(name = name, email = email) else null
    }
    return if (isValidEmailAddress(trimmed)) Address(name = null, email = trimmed) else null
}

private fun formatAddressForPrefill(address: Address): String {
    val name = address.name?.trim()?.takeIf { it.isNotEmpty() }
    return if (name != null) "$name <${address.email}>" else address.email
}

private fun prefixSubject(subject: String, prefix: String): String {
    val trimmed = subject.trim()
    return if (trimmed.startsWith(prefix, ignoreCase = true)) trimmed else "$prefix $trimmed".trim()
}

private fun buildQuotedBlock(email: EmailSummary, originalText: String): String {
    val sender = email.from.firstOrNull()?.let { addr ->
        addr.name?.takeIf { it.isNotBlank() }?.let { "$it <${addr.email}>" } ?: addr.email
    } ?: "Unknown sender"
    val quotedLines = originalText.lines().joinToString("\n") { "> $it" }
    return "On earlier message, $sender wrote:\n$quotedLines"
}

private fun buildForwardedBlock(email: EmailSummary, originalText: String): String {
    val sender = email.from.firstOrNull()?.email.orEmpty()
    val subject = email.subject.orEmpty()
    return buildString {
        append("---------- Forwarded message ---------\n")
        if (sender.isNotBlank()) append("From: $sender\n")
        if (subject.isNotBlank()) append("Subject: $subject\n")
        append("\n")
        append(originalText)
    }
}
