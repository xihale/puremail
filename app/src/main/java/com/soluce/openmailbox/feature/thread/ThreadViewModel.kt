package com.soluce.openmailbox.feature.thread

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.soluce.openmailbox.core.Category
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.EmailSummary
import com.soluce.openmailbox.core.Keyword
import com.soluce.openmailbox.core.Mailbox
import com.soluce.openmailbox.core.RenderedBody
import com.soluce.openmailbox.core.ThreadReminder
import com.soluce.openmailbox.core.UnsubscribeOutcome
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.SettingsRepository
import com.soluce.openmailbox.data.UserSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ThreadEvent {
    data object NavigateBack : ThreadEvent
    data class OpenUrl(val url: String) : ThreadEvent
    data class ShowMessage(val message: String) : ThreadEvent
    data class ShareSourceFile(val path: String) : ThreadEvent
}

@Immutable
data class ThreadUiState(
    val threadId: String,
    val mailboxId: String,
    val emails: List<EmailSummary> = emptyList(),
    val bodies: Map<String, RenderedBody> = emptyMap(),
    val loadingBodyIds: Set<String> = emptySet(),
    val expandedEmailIds: Set<String> = emptySet(),
    val remoteImagesAllowedIds: Set<String> = emptySet(),
    val unsubscribedEmailIds: Set<String> = emptySet(),
    val unsubscribingEmailId: String? = null,
    val reminder: ThreadReminder = ThreadReminder(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val showRemindSheet: Boolean = false,
    val showMoveSheet: Boolean = false,
    val showCategorySheet: Boolean = false,
) {
    val latestEmail: EmailSummary? get() = emails.lastOrNull()
    val subject: String get() = latestEmail?.subject?.takeIf { it.isNotBlank() } ?: "(No subject)"
    val isFlagged: Boolean get() = emails.any { it.isFlagged }
}

class ThreadViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    val threadId: String,
    val mailboxId: String,
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ThreadUiState(threadId = threadId, mailboxId = mailboxId),
    )
    val uiState: StateFlow<ThreadUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ThreadEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ThreadEvent> = _events.asSharedFlow()

    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val settings: StateFlow<UserSettings> = settingsRepository.settings

    private var loadJob: Job? = null

    init {
        loadThread()
    }

    fun loadThread() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                withContext(ioDispatcher) {
                    coroutineScope {
                        val emailsDeferred = async {
                            mailRepository.threadEmails(threadId, mailboxId)
                                .sortedBy { it.receivedAt }
                        }
                        val reminderDeferred = async {
                            runCatching {
                                mailRepository.threadReminder(mailboxId, threadId)
                            }.getOrDefault(ThreadReminder())
                        }
                        emailsDeferred.await() to reminderDeferred.await()
                    }
                }
            }.onSuccess { (emails, reminder) ->
                val defaultExpanded = buildSet {
                    emails.filter { !it.isSeen }.forEach { add(it.id) }
                    emails.lastOrNull()?.let { add(it.id) }
                }
                _uiState.update {
                    it.copy(
                        emails = emails,
                        expandedEmailIds = defaultExpanded,
                        reminder = reminder,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
                // Mark unseen messages as read on IO
                val unseenIds = emails.filter { !it.isSeen }.map { it.id }
                if (unseenIds.isNotEmpty()) {
                    viewModelScope.launch(ioDispatcher) {
                        runCatching {
                            mailRepository.setKeywords(unseenIds, add = listOf(Keyword.SEEN))
                        }
                    }
                }
                // Load bodies for expanded emails
                defaultExpanded.forEach { emailId -> loadBody(emailId) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Failed to load conversation",
                    )
                }
            }
        }
    }

    fun toggleExpand(emailId: String) {
        val willExpand = emailId !in _uiState.value.expandedEmailIds
        _uiState.update { state ->
            val updated = state.expandedEmailIds.toMutableSet()
            if (willExpand) updated.add(emailId) else updated.remove(emailId)
            state.copy(expandedEmailIds = updated)
        }
        if (willExpand && emailId !in _uiState.value.bodies) {
            loadBody(emailId)
        }
    }

    private fun loadBody(emailId: String) {
        if (emailId in _uiState.value.loadingBodyIds || emailId in _uiState.value.bodies) return
        viewModelScope.launch {
            _uiState.update { it.copy(loadingBodyIds = it.loadingBodyIds + emailId) }
            runCatching { withContext(ioDispatcher) { mailRepository.body(emailId) } }
                .onSuccess { body ->
                    _uiState.update {
                        it.copy(
                            bodies = it.bodies + (emailId to body),
                            loadingBodyIds = it.loadingBodyIds - emailId,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            loadingBodyIds = it.loadingBodyIds - emailId,
                            errorMessage = err.message,
                        )
                    }
                }
        }
    }

    fun allowRemoteImages(emailId: String) {
        _uiState.update { it.copy(remoteImagesAllowedIds = it.remoteImagesAllowedIds + emailId) }
    }

    fun archive() {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.Archive,
                        undoMessage = "Conversation archived",
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.NavigateBack)
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Archive failed"))
            }
        }
    }

    fun delete() {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.Trash,
                        undoMessage = "Moved to Trash",
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.NavigateBack)
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Delete failed"))
            }
        }
    }

    fun markUnread() {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.markThreadUnreadWithUndo(mailboxId, threadId)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.NavigateBack)
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to mark unread"))
            }
        }
    }

    fun toggleFlag() {
        val currentlyFlagged = _uiState.value.isFlagged
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.setThreadKeywords(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        add = if (!currentlyFlagged) listOf(Keyword.FLAGGED) else emptyList(),
                        remove = if (currentlyFlagged) listOf(Keyword.FLAGGED) else emptyList(),
                    )
                }
            }.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        emails = state.emails.map { it.copy(isFlagged = !currentlyFlagged) },
                    )
                }
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to update flag"))
            }
        }
    }

    fun unsubscribe(emailId: String) {
        if (_uiState.value.unsubscribingEmailId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(unsubscribingEmailId = emailId) }
            runCatching { withContext(ioDispatcher) { mailRepository.unsubscribe(emailId) } }
                .onSuccess { outcome ->
                    _uiState.update {
                        it.copy(
                            unsubscribingEmailId = null,
                            unsubscribedEmailIds = it.unsubscribedEmailIds + emailId,
                        )
                    }
                    when (outcome) {
                        is UnsubscribeOutcome.Done -> {
                            _events.tryEmit(ThreadEvent.ShowMessage("Unsubscribed"))
                        }
                        is UnsubscribeOutcome.OpenInBrowser -> {
                            _events.tryEmit(ThreadEvent.OpenUrl(outcome.url))
                        }
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(unsubscribingEmailId = null) }
                    _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Unsubscribe failed"))
                }
        }
    }

    fun answerCalendarInvite(emailId: String, answer: String) {
        viewModelScope.launch {
            settingsRepository.setInviteAnswer(emailId, answer)
            _events.tryEmit(
                ThreadEvent.ShowMessage(
                    when (answer) {
                        "ACCEPTED" -> "Marked as Accepted"
                        "TENTATIVE" -> "Marked as Maybe"
                        else -> "Marked as Declined"
                    },
                ),
            )
        }
    }

    fun openMoveSheet() = _uiState.update { it.copy(showMoveSheet = true) }
    fun dismissMoveSheet() = _uiState.update { it.copy(showMoveSheet = false) }

    fun moveThread(destination: Destination) {
        _uiState.update { it.copy(showMoveSheet = false) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.moveThreadWithUndo(mailboxId, threadId, destination)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.NavigateBack)
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Move failed"))
            }
        }
    }

    fun openCategorySheet() = _uiState.update { it.copy(showCategorySheet = true) }
    fun dismissCategorySheet() = _uiState.update { it.copy(showCategorySheet = false) }

    fun setSenderCategory(category: Category) {
        _uiState.update { it.copy(showCategorySheet = false) }
        val sender = _uiState.value.latestEmail?.from?.firstOrNull()?.email ?: return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.setSenderCategory(sender, category)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ShowMessage("Sender moved to ${category.name.lowercase().replaceFirstChar { it.uppercase() }}"))
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to update category"))
            }
        }
    }

    fun openRemindSheet() = _uiState.update { it.copy(showRemindSheet = true) }
    fun dismissRemindSheet() = _uiState.update { it.copy(showRemindSheet = false) }

    fun setReminder(remindAtEpochMillis: Double) {
        _uiState.update { it.copy(showRemindSheet = false) }
        val targetId = _uiState.value.latestEmail?.id ?: return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.setReminder(targetId, remindAtEpochMillis)
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(reminder = ThreadReminder(remindAt = remindAtEpochMillis, reminded = false))
                }
                _events.tryEmit(ThreadEvent.ShowMessage("Reminder set"))
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to set reminder"))
            }
        }
    }

    fun clearReminder() {
        _uiState.update { it.copy(showRemindSheet = false) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.clearThreadReminders(threadId)
                }
            }.onSuccess {
                _uiState.update { it.copy(reminder = ThreadReminder()) }
                _events.tryEmit(ThreadEvent.ShowMessage("Reminder cleared"))
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to clear reminder"))
            }
        }
    }

    fun exportSource(directory: String) {
        val targetId = _uiState.value.latestEmail?.id ?: return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    mailRepository.saveSource(targetId, directory)
                }
            }.onSuccess { path ->
                _events.tryEmit(ThreadEvent.ShareSourceFile(path))
            }.onFailure { err ->
                _events.tryEmit(ThreadEvent.ShowMessage(err.message ?: "Failed to export message source"))
            }
        }
    }

    class Factory(
        private val mailRepository: MailRepository,
        private val settingsRepository: SettingsRepository,
        private val threadId: String,
        private val mailboxId: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ThreadViewModel(mailRepository, settingsRepository, threadId, mailboxId) as T
    }
}
