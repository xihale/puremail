package top.xihale.puremail.feature.thread

import android.util.Log
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadReminder
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.UnsubscribeOutcome
import top.xihale.puremail.core.resolveEffectiveRule
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.PermanentDeleteReason
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.ui.components.StreamScopeFormatter
import top.xihale.puremail.util.ExtractedVerificationCode
import top.xihale.puremail.util.HtmlPlainText
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.VerificationCodeExtractor
import top.xihale.puremail.util.runSuspendCatching
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class ThreadTriageAction {
    ARCHIVE,
    DELETE,
    MARK_UNREAD,
    MOVE,
    REPORT_SPAM,
    NOT_SPAM,
    MUTE,
}

sealed interface ThreadEvent {
    data object NavigateBack : ThreadEvent

    data class ActionCompleted(
        val action: ThreadTriageAction,
    ) : ThreadEvent

    data class OpenUrl(
        val url: String,
    ) : ThreadEvent

    data class ShowMessage(
        val message: String,
    ) : ThreadEvent

    data class ShowUnmutedMoveToInbox(
        val message: String,
        val actionLabel: String,
        val movedMessage: String,
    ) : ThreadEvent

    data class ShowMessageRes(
        @StringRes val resId: Int,
        val categoryArg: Category? = null,
        val formatArg: String? = null,
        val formatArgs: List<Any> = emptyList(),
    ) : ThreadEvent

    data class ShowPluralRes(
        @PluralsRes val resId: Int,
        val quantity: Int,
        val formatArgs: List<Any> = emptyList(),
    ) : ThreadEvent

    data class ShareSourceFile(
        val path: String,
    ) : ThreadEvent

    data class PrintDocument(
        val jobTitle: String,
        val messages: List<PrintableMessage>,
        val allowRemoteImages: Boolean,
    ) : ThreadEvent
}

enum class ThreadSheet {
    REMIND,
    MOVE,
    CATEGORY,
    DELIVERY_CADENCE,
    BLOCK_SENDER,
}

@Immutable
data class BlockSenderTarget(
    val accountId: String?,
    val senderEmail: String,
)

@Immutable
data class PreparedBodyMeta(
    val canRenderNatively: Boolean,
    val verificationCode: ExtractedVerificationCode?,
)

@Immutable
sealed interface ThreadDisplayItem {
    val key: String

    @Immutable
    data class Message(
        val email: EmailSummary,
    ) : ThreadDisplayItem {
        override val key: String get() = email.id
    }

    @Immutable
    data class FoldedMessages(
        val emails: List<EmailSummary>,
    ) : ThreadDisplayItem {
        override val key: String get() = "folded_${emails.first().id}_${emails.last().id}"
        val count: Int get() = emails.size
    }
}

internal fun buildThreadDisplayItems(
    emails: List<EmailSummary>,
    expandedEmailIds: Set<String>,
    firstUnreadEmailId: String?,
    isMiddleRunUnfolded: Boolean,
): List<ThreadDisplayItem> {
    if (emails.size <= 1 || isMiddleRunUnfolded) {
        return emails.map { ThreadDisplayItem.Message(it) }
    }
    val boundaryIndex =
        firstUnreadEmailId
            ?.let { id -> emails.indexOfFirst { it.id == id } }
            ?.takeIf { it > 0 }
            ?: emails.lastIndex
    if (boundaryIndex <= 1) {
        return emails.map { ThreadDisplayItem.Message(it) }
    }

    val result = mutableListOf<ThreadDisplayItem>()
    result.add(ThreadDisplayItem.Message(emails[0]))

    var index = 1
    while (index < boundaryIndex) {
        val email = emails[index]
        if (email.isSeen && email.id !in expandedEmailIds) {
            val runStart = index
            while (index < boundaryIndex && emails[index].isSeen && emails[index].id !in expandedEmailIds) {
                index++
            }
            val run = emails.subList(runStart, index)
            if (run.size >= ThreadViewModel.MIN_FOLDED_READ_RUN) {
                result.add(ThreadDisplayItem.FoldedMessages(run))
            } else {
                run.forEach { result.add(ThreadDisplayItem.Message(it)) }
            }
        } else {
            result.add(ThreadDisplayItem.Message(email))
            index++
        }
    }

    for (j in boundaryIndex until emails.size) {
        result.add(ThreadDisplayItem.Message(emails[j]))
    }
    return result
}

@Immutable
data class ThreadUiState(
    val threadId: String,
    val mailboxId: String,
    val focusedEmailId: String? = null,
    val isFullConversationExpanded: Boolean = false,
    val hiddenSiblingCount: Int = 0,
    val emails: List<EmailSummary> = emptyList(),
    val bodies: Map<String, RenderedBody> = emptyMap(),
    val bodyMeta: Map<String, PreparedBodyMeta> = emptyMap(),
    val loadingBodyIds: Set<String> = emptySet(),
    val bodyErrors: Map<String, Int> = emptyMap(),
    val expandedEmailIds: Set<String> = emptySet(),
    val initialFirstUnreadEmailId: String? = null,
    val initialScrollTargetEmailId: String? = null,
    val isMiddleRunUnfolded: Boolean = false,
    val remoteImagesAllowedIds: Set<String> = emptySet(),
    val unsubscribedEmailIds: Set<String> = emptySet(),
    val unsubscribingEmailId: String? = null,
    val sendingInviteAnswers: Map<String, String> = emptyMap(),
    val reminder: ThreadReminder = ThreadReminder(),
    val threadCategory: Category = Category.PRIMARY,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isLoading: Boolean = true,
    val isPreparingPrint: Boolean = false,
    val isExportingSource: Boolean = false,
    val bulkAttachmentExports: Map<String, BulkAttachmentExportProgress> = emptyMap(),
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val activeSheet: ThreadSheet? = null,
    val blockSenderTarget: BlockSenderTarget? = null,
    val pendingNotSpamUnblockTarget: BlockSenderTarget? = null,
    val pendingPermanentDeleteReason: PermanentDeleteReason? = null,
    val findQuery: String = "",
    val findMatchCounts: Map<String, Int> = emptyMap(),
) {
    val latestEmail: EmailSummary? get() = emails.lastOrNull()
    val subject: String get() = latestEmail?.subject?.takeIf { it.isNotBlank() } ?: "(No subject)"
    val isFlagged: Boolean get() = emails.any { it.isFlagged }
    val savingAllAttachmentsEmailIds: Set<String> get() = bulkAttachmentExports.keys
    val areAllEmailsExpanded: Boolean get() = emails.size > 1 && emails.all { it.id in expandedEmailIds }
    val displayItems: List<ThreadDisplayItem>
        get() =
            buildThreadDisplayItems(
                emails = emails,
                expandedEmailIds = expandedEmailIds,
                firstUnreadEmailId = initialFirstUnreadEmailId,
                isMiddleRunUnfolded = isMiddleRunUnfolded,
            )
}

class ThreadViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    val threadId: String,
    val mailboxId: String,
    val focusedEmailId: String? = null,
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
    initiallyActive: Boolean = true,
    bulkAttachmentExporter: BulkAttachmentExporter? = null,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val extractSearchableText: (RenderedBody) -> String = ::extractSearchableBodyText,
) : ViewModel() {
    private val resolvedBulkAttachmentExporter: BulkAttachmentExporter =
        bulkAttachmentExporter
            ?: BulkAttachmentExporter(
                scope = mailRepository.applicationScope,
                mailRepository = mailRepository,
                attachmentsCacheDirProvider = {
                    File(System.getProperty("java.io.tmpdir"), "puremail_attachments_cache")
                },
                emlTempRootDirProvider = {
                    File(System.getProperty("java.io.tmpdir"), BulkAttachmentExporter.DIR_EML_BULK_SAVE)
                },
                touchAttachmentFile = {},
                defaultExportToDownloads = { _, _, _ ->
                    Result.failure(IllegalStateException("No attachment downloads exporter configured"))
                },
                ioDispatcher = ioDispatcher,
            )

    private val _uiState =
        MutableStateFlow(
            ThreadUiState(
                threadId = threadId,
                mailboxId = mailboxId,
                focusedEmailId = focusedEmailId,
            ),
        )
    val uiState: StateFlow<ThreadUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ThreadEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ThreadEvent> = _events.asSharedFlow()

    val bulkAttachmentEvents: SharedFlow<BulkAttachmentExportEvent>
        get() = resolvedBulkAttachmentExporter.events

    val mailboxes: StateFlow<List<Mailbox>> = mailRepository.mailboxes
    val settings: StateFlow<UserSettings> = settingsRepository.settings
    val streamRules: StateFlow<List<StreamRule>> = mailRepository.streamRules

    private var allThreadEmails: List<EmailSummary> = emptyList()
    private val searchableBodyTextCache = ConcurrentHashMap<String, String>()
    private var loadJob: Job? = null
    private var expandAllJob: Job? = null
    private var findIndexJob: Job? = null
    private var printJob: Job? = null
    private var exportSourceJob: Job? = null
    private var isPageActive: Boolean = initiallyActive
    private var hasMarkedReadForCurrentVisit: Boolean = false
    private var pendingPermanentDeletedMessage: String = "Deleted forever"

    init {
        loadThread()
        viewModelScope.launch {
            resolvedBulkAttachmentExporter.activeExports.collect { active ->
                val emailExports =
                    buildMap {
                        active.forEach { (key, progress) ->
                            if (key is BulkAttachmentExportKey.Email) {
                                put(key.emailId, progress)
                            }
                        }
                    }
                _uiState.update { state ->
                    if (state.bulkAttachmentExports == emailExports) {
                        state
                    } else {
                        state.copy(bulkAttachmentExports = emailExports)
                    }
                }
            }
        }
    }

    /**
     * Updates whether this thread page is the settled active page in a pager.
     * Only expanded unseen messages are marked as read once the page becomes active.
     */
    fun setPageActive(active: Boolean) {
        isPageActive = active
        if (active && !hasMarkedReadForCurrentVisit) {
            val state = _uiState.value
            if (state.emails.isNotEmpty()) {
                markExpandedUnseenAsRead(state.emails, state.expandedEmailIds)
            }
        }
    }

    private fun markExpandedUnseenAsRead(
        emails: List<EmailSummary>,
        expandedIds: Set<String>,
    ) {
        hasMarkedReadForCurrentVisit = true
        val unseenIds = emails.filter { !it.isSeen && it.id in expandedIds }.map { it.id }
        if (unseenIds.isNotEmpty()) {
            markEmailsAsRead(unseenIds)
        }
    }

    private fun markEmailsAsRead(emailIds: List<String>) {
        if (emailIds.isEmpty()) return
        val unseenSet = emailIds.toSet()
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setKeywords(emailIds, add = listOf(Keyword.SEEN))
            }.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        emails =
                            state.emails.map { email ->
                                if (email.id in unseenSet) email.copy(isSeen = true) else email
                            },
                    )
                }
            }
        }
    }

    private fun computeDefaultExpandedIds(emails: List<EmailSummary>): Set<String> {
        val latest = emails.lastOrNull() ?: return emptySet()
        val unreadEmails = emails.filter { !it.isSeen }
        val autoExpandedUnread =
            if (unreadEmails.size <= MAX_AUTO_EXPANDED_UNREAD) {
                unreadEmails
            } else if (!latest.isSeen) {
                unreadEmails.take(MAX_AUTO_EXPANDED_UNREAD - 1) + latest
            } else {
                unreadEmails.take(MAX_AUTO_EXPANDED_UNREAD)
            }
        return buildSet {
            autoExpandedUnread.forEach { add(it.id) }
            add(latest.id)
        }
    }

    private data class ThreadLoadResult(
        val allEmails: List<EmailSummary>,
        val visibleEmails: List<EmailSummary>,
        val hiddenSiblingCount: Int,
        val defaultExpanded: Set<String>,
        val reminder: ThreadReminder,
        val initialBodies: Map<String, RenderedBody>,
        val initialMeta: Map<String, PreparedBodyMeta>,
        val threadCategory: Category,
        val isPinned: Boolean,
        val isMuted: Boolean,
    )

    private fun activeFocusedEmailId(): String? =
        if (focusedEmailId != null && !_uiState.value.isFullConversationExpanded) {
            focusedEmailId
        } else {
            null
        }

    fun loadThread() {
        loadJob?.cancel()
        expandAllJob?.cancel()
        findIndexJob?.cancel()
        searchableBodyTextCache.clear()
        loadJob =
            viewModelScope.launch {
                _uiState.update { it.copy(isLoading = true, errorMessage = null, errorMessageRes = null) }
                runSuspendCatching {
                    withContext(ioDispatcher) {
                        val cachedCategory = mailRepository.cachedThreadCategory(mailboxId, threadId)
                        coroutineScope {
                            val emailsDeferred =
                                async {
                                    mailRepository
                                        .threadEmails(threadId, mailboxId)
                                        .sortedBy { it.receivedAt }
                                }
                            val reminderDeferred =
                                async {
                                    runSuspendCatching {
                                        mailRepository.threadReminder(mailboxId, threadId)
                                    }.getOrDefault(ThreadReminder())
                                }
                            val pinnedDeferred =
                                async {
                                    runSuspendCatching {
                                        fetchIsPinned(activeFocusedEmailId())
                                    }.getOrDefault(false)
                                }
                            val mutedDeferred =
                                async {
                                    runSuspendCatching {
                                        mailRepository.threadIsMuted(threadId)
                                    }.getOrDefault(false)
                                }
                            val allEmails = emailsDeferred.await()
                            val singleTarget =
                                activeFocusedEmailId()?.let { targetId ->
                                    allEmails.firstOrNull { it.id == targetId }
                                }
                            val visibleEmails =
                                if (singleTarget != null) {
                                    listOf(singleTarget)
                                } else {
                                    allEmails
                                }
                            val hiddenSiblingCount =
                                if (singleTarget != null) {
                                    (allEmails.size - 1).coerceAtLeast(0)
                                } else {
                                    0
                                }
                            val latest = visibleEmails.lastOrNull()
                            val defaultExpanded =
                                if (singleTarget != null) {
                                    setOf(singleTarget.id)
                                } else {
                                    computeDefaultExpandedIds(visibleEmails)
                                }
                            val initialBodies = mutableMapOf<String, RenderedBody>()
                            val initialMeta = mutableMapOf<String, PreparedBodyMeta>()
                            visibleEmails
                                .filter { it.id in defaultExpanded }
                                .forEach { email ->
                                    mailRepository.cachedBody(email.id)?.let { body ->
                                        initialBodies[email.id] = body
                                        initialMeta[email.id] = prepareBodyMeta(body, email.subject)
                                    }
                                }
                            val streamKeyCategory =
                                StreamScopeFormatter.parseCategoryFromStreamKey(latest?.streamKey)
                            val resolvedCategory =
                                cachedCategory
                                    ?: latest?.category?.takeIf { it != Category.PRIMARY }
                                    ?: streamKeyCategory?.takeIf { it != Category.PRIMARY }
                                    ?: runSuspendCatching {
                                        mailRepository.threadCategoryOrNull(mailboxId, threadId)
                                    }.getOrNull()
                                    ?: streamKeyCategory
                                    ?: latest?.category
                                    ?: Category.PRIMARY
                            ThreadLoadResult(
                                allEmails = allEmails,
                                visibleEmails = visibleEmails,
                                hiddenSiblingCount = hiddenSiblingCount,
                                defaultExpanded = defaultExpanded,
                                reminder = reminderDeferred.await(),
                                initialBodies = initialBodies,
                                initialMeta = initialMeta,
                                threadCategory = resolvedCategory,
                                isPinned = pinnedDeferred.await(),
                                isMuted = mutedDeferred.await(),
                            )
                        }
                    }
                }.onSuccess { result ->
                    allThreadEmails = result.allEmails
                    val emails = result.visibleEmails
                    val reminder = result.reminder
                    val defaultExpanded = result.defaultExpanded
                    val firstUnreadEmailId = emails.firstOrNull { !it.isSeen }?.id
                    val initialScrollTargetEmailId =
                        if (emails.size <= 1) {
                            null
                        } else {
                            firstUnreadEmailId ?: emails.lastOrNull { it.id in defaultExpanded }?.id
                        }
                    _uiState.update {
                        it.copy(
                            emails = emails,
                            hiddenSiblingCount = result.hiddenSiblingCount,
                            bodies = it.bodies + result.initialBodies,
                            bodyMeta = it.bodyMeta + result.initialMeta,
                            expandedEmailIds = defaultExpanded,
                            initialFirstUnreadEmailId = firstUnreadEmailId,
                            initialScrollTargetEmailId = initialScrollTargetEmailId,
                            isMiddleRunUnfolded = false,
                            reminder = reminder,
                            threadCategory = result.threadCategory,
                            isPinned = result.isPinned,
                            isMuted = result.isMuted,
                            isLoading = false,
                            errorMessage = null,
                            errorMessageRes = null,
                        )
                    }
                    // Mark only expanded unseen messages as read when this page is settled and active
                    if (isPageActive && !hasMarkedReadForCurrentVisit) {
                        markExpandedUnseenAsRead(emails, defaultExpanded)
                    }
                    // Fallback: load any expanded email whose body wasn't already pipelined
                    defaultExpanded
                        .filter { it !in result.initialBodies }
                        .forEach { emailId -> loadBody(emailId) }
                    val activeFindQuery = _uiState.value.findQuery
                    if (activeFindQuery.isNotBlank()) {
                        reindexThreadFind(activeFindQuery)
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Failed loading thread $threadId: ${err.message}", err)
                    val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_load_conversation)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = null,
                            errorMessageRes = mapped.messageRes,
                        )
                    }
                }
            }
    }

    fun toggleExpand(emailId: String) {
        val currentState = _uiState.value
        val willExpand = emailId !in currentState.expandedEmailIds
        _uiState.update { state ->
            val updated = state.expandedEmailIds.toMutableSet()
            if (willExpand) updated.add(emailId) else updated.remove(emailId)
            state.copy(expandedEmailIds = updated)
        }
        if (willExpand) {
            if (emailId !in currentState.bodies) {
                loadBody(emailId)
            }
            val targetEmail = currentState.emails.firstOrNull { it.id == emailId }
            if (isPageActive && targetEmail != null && !targetEmail.isSeen) {
                markEmailsAsRead(listOf(emailId))
            }
        }
    }

    fun unfoldMiddleMessages() {
        _uiState.update { state ->
            if (state.isMiddleRunUnfolded) state else state.copy(isMiddleRunUnfolded = true)
        }
    }

    fun expandFullConversation() {
        val currentState = _uiState.value
        if (currentState.isFullConversationExpanded || allThreadEmails.isEmpty()) return
        val visibleById = currentState.emails.associateBy { it.id }
        val mergedEmails = allThreadEmails.map { email -> visibleById[email.id] ?: email }
        allThreadEmails = mergedEmails
        val nextExpanded =
            buildSet {
                addAll(computeDefaultExpandedIds(mergedEmails))
                focusedEmailId?.let { add(it) }
            }
        val firstUnreadEmailId = mergedEmails.firstOrNull { !it.isSeen }?.id
        _uiState.update { state ->
            state.copy(
                emails = mergedEmails,
                isFullConversationExpanded = true,
                hiddenSiblingCount = 0,
                expandedEmailIds = nextExpanded,
                initialFirstUnreadEmailId = firstUnreadEmailId,
                isMiddleRunUnfolded = false,
            )
        }
        if (isPageActive) {
            val newlyExpandedUnseen =
                mergedEmails
                    .filter { !it.isSeen && it.id in nextExpanded }
                    .map { it.id }
            if (newlyExpandedUnseen.isNotEmpty()) {
                markEmailsAsRead(newlyExpandedUnseen)
            }
        }
        val updatedState = _uiState.value
        nextExpanded
            .filter { it !in updatedState.bodies && it !in updatedState.loadingBodyIds }
            .forEach { emailId -> loadBody(emailId) }
        if (updatedState.findQuery.isNotBlank()) {
            reindexThreadFind(updatedState.findQuery)
        }
        refreshPinState()
    }

    /**
     * Updates the active thread-wide find query and indexes all messages in [ThreadUiState.emails]
     * in chronological order, including folded middle clusters, collapsed cards, and off-screen
     * cards. Missing bodies are loaded in the background without mutating read state, remote-image
     * policies, or expanding non-matching messages.
     */
    fun updateFindQuery(query: String) {
        if (query == _uiState.value.findQuery) return
        findIndexJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { state ->
                state.copy(
                    findQuery = "",
                    findMatchCounts = emptyMap(),
                )
            }
            return
        }
        _uiState.update { state ->
            state.copy(
                findQuery = query,
                findMatchCounts = emptyMap(),
            )
        }
        reindexThreadFind(query)
    }

    /**
     * Reveals a message containing the active find match by unfolding the middle cluster (if the
     * message is currently folded), expanding only that message card (leaving zero-match collapsed
     * cards collapsed), and ensuring its body is loaded.
     */
    fun revealMessageForFind(emailId: String) {
        val currentState = _uiState.value
        val targetEmail = currentState.emails.firstOrNull { it.id == emailId } ?: return
        val isInFoldedCluster =
            currentState.displayItems.any { item ->
                item is ThreadDisplayItem.FoldedMessages && item.emails.any { it.id == emailId }
            }
        val needsExpand = emailId !in currentState.expandedEmailIds
        if (isInFoldedCluster || needsExpand) {
            _uiState.update { state ->
                state.copy(
                    isMiddleRunUnfolded = state.isMiddleRunUnfolded || isInFoldedCluster,
                    expandedEmailIds = state.expandedEmailIds + emailId,
                )
            }
        }
        if (emailId !in currentState.bodies && emailId !in currentState.loadingBodyIds) {
            loadBody(emailId)
        }
        if (needsExpand && isPageActive && !targetEmail.isSeen) {
            markEmailsAsRead(listOf(emailId))
        }
    }

    private fun countCachedBodyFindMatches(
        emailId: String,
        body: RenderedBody,
        query: String,
    ): Int {
        if (query.isBlank()) return 0
        val searchable = searchableBodyTextCache.computeIfAbsent(emailId) { extractSearchableText(body) }
        if (searchable.isEmpty()) return 0
        return findMatchRanges(searchable, query).size
    }

    private fun launchSingleEmailFindRecount(
        emailId: String,
        body: RenderedBody,
        query: String,
    ) {
        viewModelScope.launch {
            if (_uiState.value.findQuery != query) return@launch
            val count =
                withContext(defaultDispatcher) {
                    countCachedBodyFindMatches(emailId, body, query)
                }
            _uiState.update { state ->
                if (state.findQuery != query) {
                    state
                } else {
                    val nextCounts =
                        if (count > 0) {
                            state.findMatchCounts + (emailId to count)
                        } else {
                            state.findMatchCounts - emailId
                        }
                    if (nextCounts == state.findMatchCounts) {
                        state
                    } else {
                        state.copy(findMatchCounts = nextCounts)
                    }
                }
            }
        }
    }

    private fun reindexThreadFind(query: String) {
        findIndexJob?.cancel()
        if (query.isBlank()) return
        val snapshot = _uiState.value
        val emails = snapshot.emails
        if (emails.isEmpty()) return

        findIndexJob =
            viewModelScope.launch {
                val (initialCounts, resolvedEmailIds) =
                    withContext(defaultDispatcher) {
                        val counts = mutableMapOf<String, Int>()
                        val resolved = mutableSetOf<String>()
                        for (email in emails) {
                            val cachedText = searchableBodyTextCache[email.id]
                            if (cachedText != null) {
                                resolved.add(email.id)
                                if (cachedText.isNotEmpty()) {
                                    val count = findMatchRanges(cachedText, query).size
                                    if (count > 0) {
                                        counts[email.id] = count
                                    }
                                }
                            } else {
                                val body = snapshot.bodies[email.id] ?: mailRepository.cachedBody(email.id)
                                if (body != null) {
                                    resolved.add(email.id)
                                    val count = countCachedBodyFindMatches(email.id, body, query)
                                    if (count > 0) {
                                        counts[email.id] = count
                                    }
                                }
                            }
                        }
                        counts.toMap() to resolved.toSet()
                    }
                val current = _uiState.value
                if (current.findQuery != query) return@launch
                if (initialCounts.isNotEmpty()) {
                    _uiState.update { state ->
                        if (state.findQuery != query) {
                            state
                        } else {
                            state.copy(findMatchCounts = state.findMatchCounts + initialCounts)
                        }
                    }
                }

                val missingEmails =
                    emails.filter { email ->
                        val latest = _uiState.value
                        email.id !in resolvedEmailIds &&
                            email.id !in latest.bodies &&
                            email.id !in latest.loadingBodyIds
                    }
                if (missingEmails.isEmpty()) return@launch

                val semaphore = Semaphore(PRINT_BODY_LOAD_PARALLELISM)
                for (batch in missingEmails.chunked(FIND_BACKGROUND_BATCH_SIZE)) {
                    if (_uiState.value.findQuery != query) return@launch
                    val batchCounts =
                        coroutineScope {
                            batch
                                .map { email ->
                                    async {
                                        semaphore.withPermit {
                                            if (_uiState.value.findQuery != query) return@withPermit null
                                            val loadedBody = loadBodyForFindSuspend(email.id) ?: return@withPermit null
                                            if (_uiState.value.findQuery != query) return@withPermit null
                                            val count =
                                                withContext(defaultDispatcher) {
                                                    countCachedBodyFindMatches(email.id, loadedBody, query)
                                                }
                                            if (count > 0) email.id to count else null
                                        }
                                    }
                                }.awaitAll()
                                .filterNotNull()
                                .toMap()
                        }
                    if (_uiState.value.findQuery != query) return@launch
                    if (batchCounts.isNotEmpty()) {
                        _uiState.update { state ->
                            if (state.findQuery != query) {
                                state
                            } else {
                                state.copy(findMatchCounts = state.findMatchCounts + batchCounts)
                            }
                        }
                    }
                }
            }
    }

    private suspend fun loadBodyForFindSuspend(emailId: String): RenderedBody? {
        _uiState.value.bodies[emailId]?.let { return it }
        mailRepository.cachedBody(emailId)?.let { return it }
        if (emailId in _uiState.value.loadingBodyIds) return null
        return try {
            withTimeout(BODY_LOAD_TIMEOUT_MS) {
                withContext(ioDispatcher) {
                    mailRepository.body(emailId)
                }
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            Log.w(TAG, "Background find body load failed for emailId=$emailId: ${err.message}", err)
            null
        }
    }

    fun expandAll() {
        val state = _uiState.value
        if (state.emails.size <= 1) return
        val allIds = state.emails.map { it.id }.toSet()
        _uiState.update { current ->
            current.copy(
                expandedEmailIds = allIds,
                isMiddleRunUnfolded = true,
            )
        }
        if (isPageActive) {
            val unseenIds = state.emails.filter { !it.isSeen }.map { it.id }
            if (unseenIds.isNotEmpty()) {
                markEmailsAsRead(unseenIds)
            }
        }
        val missingEmails =
            state.emails.filter { it.id !in state.bodies && it.id !in state.loadingBodyIds }
        if (missingEmails.isEmpty()) return

        expandAllJob?.cancel()
        val fallbackSubject = state.latestEmail?.subject
        expandAllJob =
            viewModelScope.launch {
                val semaphore = Semaphore(PRINT_BODY_LOAD_PARALLELISM)
                coroutineScope {
                    missingEmails.forEach { email ->
                        launch {
                            semaphore.withPermit {
                                loadBodySuspend(
                                    emailId = email.id,
                                    emailSubject = email.subject?.takeIf { it.isNotBlank() } ?: fallbackSubject,
                                )
                            }
                        }
                    }
                }
            }
    }

    fun collapseAll() {
        val state = _uiState.value
        if (state.emails.size <= 1) return
        expandAllJob?.cancel()
        val latestOnly =
            state.latestEmail
                ?.id
                ?.let { setOf(it) }
                .orEmpty()
        _uiState.update { current ->
            current.copy(
                expandedEmailIds = latestOnly,
                isMiddleRunUnfolded = false,
            )
        }
    }

    private fun prepareBodyMeta(
        body: RenderedBody,
        emailSubject: String?,
    ): PreparedBodyMeta {
        val html = body.html
        val canRenderNatively =
            html.isNullOrBlank() ||
                HtmlComplexityClassifier.canRenderNatively(html)
        val verificationCode =
            VerificationCodeExtractor.extract(
                subject = emailSubject,
                text = body.text,
                html = html,
            )
        return PreparedBodyMeta(
            canRenderNatively = canRenderNatively,
            verificationCode = verificationCode,
        )
    }

    private suspend fun fetchPreparedBody(
        emailId: String,
        emailSubject: String?,
    ): Pair<RenderedBody, PreparedBodyMeta> {
        val body = mailRepository.body(emailId)
        return body to prepareBodyMeta(body, emailSubject)
    }

    fun retryBody(emailId: String) {
        _uiState.update { it.copy(bodyErrors = it.bodyErrors - emailId) }
        loadBody(emailId)
    }

    private fun loadBody(emailId: String) {
        if (emailId in _uiState.value.loadingBodyIds || emailId in _uiState.value.bodies) return
        val emailSubject =
            _uiState.value.emails
                .firstOrNull { it.id == emailId }
                ?.subject
                ?.takeIf { it.isNotBlank() }
                ?: _uiState.value.latestEmail?.subject
        viewModelScope.launch {
            loadBodySuspend(emailId, emailSubject)
        }
    }

    private suspend fun loadBodySuspend(
        emailId: String,
        emailSubject: String?,
    ) {
        if (emailId in _uiState.value.loadingBodyIds || emailId in _uiState.value.bodies) return
        _uiState.update {
            it.copy(
                loadingBodyIds = it.loadingBodyIds + emailId,
                bodyErrors = it.bodyErrors - emailId,
            )
        }
        try {
            val (body, meta) =
                withTimeout(BODY_LOAD_TIMEOUT_MS) {
                    withContext(ioDispatcher) {
                        fetchPreparedBody(emailId, emailSubject)
                    }
                }
            val queryAtLoad = _uiState.value.findQuery
            val precomputedCount =
                if (queryAtLoad.isNotBlank()) {
                    withContext(defaultDispatcher) {
                        countCachedBodyFindMatches(emailId, body, queryAtLoad)
                    }
                } else {
                    null
                }
            var queryChangedDuringLoad: String? = null
            _uiState.update { state ->
                queryChangedDuringLoad = null
                val currentQuery = state.findQuery
                val updatedCounts =
                    when {
                        currentQuery.isBlank() -> {
                            state.findMatchCounts
                        }

                        currentQuery == queryAtLoad && precomputedCount != null -> {
                            if (precomputedCount > 0) {
                                state.findMatchCounts + (emailId to precomputedCount)
                            } else {
                                state.findMatchCounts - emailId
                            }
                        }

                        else -> {
                            queryChangedDuringLoad = currentQuery
                            state.findMatchCounts
                        }
                    }
                state.copy(
                    bodies = state.bodies + (emailId to body),
                    bodyMeta = state.bodyMeta + (emailId to meta),
                    loadingBodyIds = state.loadingBodyIds - emailId,
                    bodyErrors = state.bodyErrors - emailId,
                    findMatchCounts = updatedCounts,
                )
            }
            val changedQuery = queryChangedDuringLoad
            if (!changedQuery.isNullOrBlank()) {
                launchSingleEmailFindRecount(emailId = emailId, body = body, query = changedQuery)
            }
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Timed out loading body for emailId=$emailId after ${BODY_LOAD_TIMEOUT_MS}ms")
            _uiState.update {
                it.copy(
                    loadingBodyIds = it.loadingBodyIds - emailId,
                    bodyErrors = it.bodyErrors + (emailId to R.string.thread_error_load_body),
                )
            }
        } catch (err: CancellationException) {
            _uiState.update {
                it.copy(loadingBodyIds = it.loadingBodyIds - emailId)
            }
            throw err
        } catch (err: Throwable) {
            Log.w(TAG, "Failed loading body for emailId=$emailId: ${err.message}", err)
            val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.thread_error_load_body)
            _uiState.update {
                it.copy(
                    loadingBodyIds = it.loadingBodyIds - emailId,
                    bodyErrors = it.bodyErrors + (emailId to mapped.messageRes),
                )
            }
        }
    }

    fun allowRemoteImages(emailId: String) {
        _uiState.update { it.copy(remoteImagesAllowedIds = it.remoteImagesAllowedIds + emailId) }
    }

    fun alwaysAllowRemoteImagesFromSender(senderEmail: String) {
        val normalized = SettingsRepository.normalizeAllowedRemoteImageSender(senderEmail) ?: return
        viewModelScope.launch {
            settingsRepository.allowRemoteImageSender(normalized)
        }
    }

    private fun emitError(
        err: Throwable,
        @StringRes fallbackResId: Int,
    ) {
        Log.w(TAG, "Thread action failed: ${err.message}", err)
        val mapped = UserFacingErrorMapper.map(err, fallbackRes = fallbackResId)
        _events.tryEmit(ThreadEvent.ShowMessageRes(mapped.messageRes))
    }

    fun archive(undoMessage: String = "Conversation archived") {
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = Destination.Archive,
                        undoMessage = undoMessage,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.Archive,
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.ARCHIVE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_archive)
            }
        }
    }

    private suspend fun fetchIsPinned(singleEmailId: String?): Boolean =
        if (singleEmailId != null) {
            mailRepository.gateway
                .listPinnedThreads(
                    scope = ThreadScope.Mailbox(mailboxId),
                    groupByThread = false,
                ).any { it.latest.id == singleEmailId }
        } else {
            mailRepository.gateway
                .threadSummariesByIds(
                    threadIds = listOf(threadId),
                    accountId = null,
                    preferredMailboxId = mailboxId,
                ).firstOrNull()
                ?.isPinned == true
        }

    fun refreshPinState() {
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            val (pinned, muted) =
                withContext(ioDispatcher) {
                    val pinnedValue =
                        runSuspendCatching {
                            fetchIsPinned(singleEmailId)
                        }.getOrNull()
                    val mutedValue =
                        runSuspendCatching {
                            mailRepository.threadIsMuted(threadId)
                        }.getOrNull()
                    pinnedValue to mutedValue
                }
            _uiState.update { state ->
                state.copy(
                    isPinned = pinned ?: state.isPinned,
                    isMuted = muted ?: state.isMuted,
                )
            }
        }
    }

    fun mute(undoMessage: String = "Conversation muted") {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.muteThread(
                    mailboxId = mailboxId,
                    threadId = threadId,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                _uiState.update { it.copy(isMuted = true) }
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MUTE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_mute)
            }
        }
    }

    fun unmute(
        unmutedMessage: String = "Conversation unmuted",
        moveToInboxLabel: String = "Move to Inbox",
        movedToInboxMessage: String = "Moved to Inbox",
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.unmuteThread(threadId)
            }.onSuccess {
                _uiState.update { it.copy(isMuted = false) }
                val currentMailbox = mailboxes.value.firstOrNull { it.id == mailboxId }
                val accountId = currentMailbox?.accountId ?: _uiState.value.latestEmail?.accountId
                val hasInboxTarget =
                    currentMailbox?.role != MailboxRole.INBOX &&
                        accountId != null &&
                        mailboxes.value.any { it.accountId == accountId && it.role == MailboxRole.INBOX }
                if (hasInboxTarget) {
                    _events.tryEmit(
                        ThreadEvent.ShowUnmutedMoveToInbox(
                            message = unmutedMessage,
                            actionLabel = moveToInboxLabel,
                            movedMessage = movedToInboxMessage,
                        ),
                    )
                } else {
                    _events.tryEmit(ThreadEvent.ShowMessage(unmutedMessage))
                }
            }.onFailure { err ->
                emitError(err, R.string.thread_error_unmute)
            }
        }
    }

    fun moveToInbox(movedMessage: String = "Moved to Inbox") {
        val accountId =
            mailboxes.value.firstOrNull { it.id == mailboxId }?.accountId
                ?: _uiState.value.latestEmail?.accountId
                ?: return
        val inboxMailbox =
            mailboxes.value.firstOrNull { it.accountId == accountId && it.role == MailboxRole.INBOX }
                ?: return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveThreadWithUndo(
                    mailboxId = mailboxId,
                    threadId = threadId,
                    destination = Destination.Mailbox(inboxMailbox.id),
                    undoMessage = movedMessage,
                )
            }.onSuccess {
                _uiState.update { it.copy(isMuted = false) }
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MOVE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_move)
            }
        }
    }

    fun togglePin(
        pinnedUndoMessage: String = "Pinned to top",
        unpinnedUndoMessage: String = "Unpinned",
    ) {
        val previous = _uiState.value.isPinned
        val nextPinned = !previous
        val singleEmailId = activeFocusedEmailId()
        _uiState.update { it.copy(isPinned = nextPinned) }
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.setEmailsKeywordsWithUndo(
                        emailIds = listOf(singleEmailId),
                        add = if (nextPinned) listOf(Keyword.PINNED) else emptyList(),
                        remove = if (nextPinned) emptyList() else listOf(Keyword.PINNED),
                        undoMessage = if (nextPinned) pinnedUndoMessage else unpinnedUndoMessage,
                    )
                } else {
                    mailRepository.setThreadKeywordsWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        add = if (nextPinned) listOf(Keyword.PINNED) else emptyList(),
                        remove = if (nextPinned) emptyList() else listOf(Keyword.PINNED),
                        undoMessage = if (nextPinned) pinnedUndoMessage else unpinnedUndoMessage,
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isPinned = previous) }
                emitError(err, R.string.thread_error_update_pin)
            }
        }
    }

    fun permanentDeleteReason(
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): PermanentDeleteReason? = mailRepository.permanentDeleteReason(mailboxId, mailboxesSnapshot)

    fun willDeletePermanently(
        mailboxesSnapshot: List<Mailbox> = mailboxes.value,
    ): Boolean = mailRepository.willDeletePermanently(mailboxId, mailboxesSnapshot)

    fun delete(
        undoMessage: String = "Moved to Trash",
        permanentDeletedMessage: String = "Deleted forever",
    ) {
        val reason = permanentDeleteReason()
        if (reason != null) {
            pendingPermanentDeletedMessage = permanentDeletedMessage
            _uiState.update { it.copy(pendingPermanentDeleteReason = reason) }
            return
        }
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = Destination.Trash,
                        undoMessage = undoMessage,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.Trash,
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.DELETE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_delete)
            }
        }
    }

    fun dismissPermanentDeleteDialog() {
        _uiState.update { it.copy(pendingPermanentDeleteReason = null) }
    }

    fun confirmPermanentDelete(deletedMessage: String? = null) {
        if (_uiState.value.pendingPermanentDeleteReason == null) return
        val resolvedMessage = deletedMessage ?: pendingPermanentDeletedMessage
        val singleEmailId = activeFocusedEmailId()
        _uiState.update { it.copy(pendingPermanentDeleteReason = null) }
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = Destination.PermanentDelete,
                        undoMessage = resolvedMessage,
                        holdMs = 0,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.PermanentDelete,
                        undoMessage = resolvedMessage,
                        holdMs = 0,
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.DELETE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_delete)
            }
        }
    }

    fun isOwnAccountEmail(email: String): Boolean = mailRepository.isOwnAccountEmail(email)

    fun isSenderBlocked(
        accountId: String?,
        senderEmail: String,
    ): Boolean {
        val normalized = senderEmail.trim().lowercase()
        if (normalized.isEmpty()) return false
        return streamRules.value.any { rule ->
            rule.scopeKind == StreamScopeKind.SENDER &&
                rule.deliveryMode == DeliveryMode.BLOCK &&
                rule.scopeValue.trim().lowercase() == normalized &&
                (accountId == null || rule.accountId == null || rule.accountId == accountId)
        }
    }

    fun reportSpam(undoMessage: String = "Reported as spam") {
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = Destination.Junk,
                        undoMessage = undoMessage,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        destination = Destination.Junk,
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.REPORT_SPAM))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_report_spam)
            }
        }
    }

    fun reportMessageSpam(
        emailId: String,
        undoMessage: String = "Reported as spam",
    ) {
        if (_uiState.value.emails.size <= 1) {
            reportSpam(undoMessage)
            return
        }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.moveEmailsWithUndo(
                    emailIds = listOf(emailId),
                    fromMailboxId = mailboxId,
                    destination = Destination.Junk,
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                val remaining = _uiState.value.emails.filterNot { it.id == emailId }
                if (remaining.isEmpty()) {
                    _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.REPORT_SPAM))
                } else {
                    _uiState.update { state ->
                        state.copy(
                            emails = remaining,
                            expandedEmailIds = state.expandedEmailIds - emailId,
                        )
                    }
                }
            }.onFailure { err ->
                emitError(err, R.string.thread_error_report_spam)
            }
        }
    }

    fun requestNotSpam(undoMessage: String = "Moved to Inbox") {
        val blockedTarget =
            _uiState.value.emails
                .asReversed()
                .firstNotNullOfOrNull { email ->
                    val senderEmail =
                        email.from
                            .firstOrNull()
                            ?.email
                            ?.trim()
                            .orEmpty()
                    if (senderEmail.isNotEmpty() && isSenderBlocked(email.accountId, senderEmail)) {
                        BlockSenderTarget(
                            accountId = email.accountId,
                            senderEmail = senderEmail.lowercase(),
                        )
                    } else {
                        null
                    }
                }
        if (blockedTarget != null) {
            _uiState.update {
                it.copy(pendingNotSpamUnblockTarget = blockedTarget)
            }
        } else {
            confirmNotSpam(undoMessage = undoMessage, alsoUnblock = false)
        }
    }

    fun dismissNotSpamUnblockDialog() {
        _uiState.update { it.copy(pendingNotSpamUnblockTarget = null) }
    }

    fun confirmNotSpam(
        undoMessage: String = "Moved to Inbox",
        alsoUnblock: Boolean = false,
    ) {
        val target = _uiState.value.pendingNotSpamUnblockTarget
        val singleEmailId = activeFocusedEmailId()
        _uiState.update { it.copy(pendingNotSpamUnblockTarget = null) }
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null && !alsoUnblock) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = Destination.Inbox,
                        undoMessage = undoMessage,
                    )
                } else {
                    mailRepository.markNotSpamWithUndo(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        undoMessage = undoMessage,
                        unblockAccountId = if (alsoUnblock) target?.accountId else null,
                        unblockSenderEmail = if (alsoUnblock) target?.senderEmail else null,
                        emailIds = singleEmailId?.let(::listOf),
                    )
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.NOT_SPAM))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_not_spam)
            }
        }
    }

    fun openBlockSenderSheet(
        accountId: String?,
        senderEmail: String,
    ) {
        val normalized = senderEmail.trim().lowercase()
        if (normalized.isEmpty() || isOwnAccountEmail(normalized)) return
        _uiState.update {
            it.copy(
                blockSenderTarget = BlockSenderTarget(accountId = accountId, senderEmail = normalized),
                activeSheet = ThreadSheet.BLOCK_SENDER,
            )
        }
    }

    fun confirmBlockSender(
        reportAsSpam: Boolean,
        undoMessage: String,
    ) {
        val target = _uiState.value.blockSenderTarget ?: return
        _uiState.update { it.copy(activeSheet = null, blockSenderTarget = null) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.blockSenderWithUndo(
                    accountId = target.accountId,
                    senderEmail = target.senderEmail,
                    undoMessage = undoMessage,
                    moveThreadMailboxId = if (reportAsSpam) mailboxId else null,
                    moveThreadId = if (reportAsSpam) threadId else null,
                )
            }.onSuccess {
                if (reportAsSpam) {
                    _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.REPORT_SPAM))
                }
            }.onFailure { err ->
                emitError(err, R.string.thread_error_block_sender)
            }
        }
    }

    fun unblockSender(
        accountId: String?,
        senderEmail: String,
        undoMessage: String,
    ) {
        val normalized = senderEmail.trim().lowercase()
        if (normalized.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.unblockSenderWithUndo(
                    accountId = accountId,
                    senderEmail = normalized,
                    undoMessage = undoMessage,
                )
            }.onFailure { err ->
                emitError(err, R.string.thread_error_unblock_sender)
            }
        }
    }

    fun markUnread() {
        hasMarkedReadForCurrentVisit = true
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.setEmailsKeywordsWithUndo(
                        emailIds = listOf(singleEmailId),
                        remove = listOf(Keyword.SEEN),
                        undoMessage = "Marked as unread",
                    )
                } else {
                    mailRepository.markThreadUnreadWithUndo(mailboxId, threadId)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MARK_UNREAD))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_mark_unread)
            }
        }
    }

    fun markUnreadFromMessage(
        emailId: String,
        undoMessage: String = "Marked as unread",
    ) {
        val emails = _uiState.value.emails
        val startIndex = emails.indexOfFirst { it.id == emailId }
        if (startIndex < 0) return
        val targetEmailIds =
            emails
                .subList(startIndex, emails.size)
                .filter { !it.isDraft }
                .map { it.id }
        if (targetEmailIds.isEmpty()) return
        hasMarkedReadForCurrentVisit = true
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setEmailsKeywordsWithUndo(
                    emailIds = targetEmailIds,
                    remove = listOf(Keyword.SEEN),
                    undoMessage = undoMessage,
                )
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MARK_UNREAD))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_mark_unread)
            }
        }
    }

    fun toggleFlag() {
        val currentlyFlagged = _uiState.value.isFlagged
        val singleEmailId = activeFocusedEmailId()
        viewModelScope.launch {
            runSuspendCatching {
                val add = if (!currentlyFlagged) listOf(Keyword.FLAGGED) else emptyList()
                val remove = if (currentlyFlagged) listOf(Keyword.FLAGGED) else emptyList()
                if (singleEmailId != null) {
                    mailRepository.setKeywords(
                        emailIds = listOf(singleEmailId),
                        add = add,
                        remove = remove,
                    )
                } else {
                    mailRepository.setThreadKeywords(
                        mailboxId = mailboxId,
                        threadId = threadId,
                        add = add,
                        remove = remove,
                    )
                }
            }.onSuccess {
                _uiState.update { state ->
                    state.copy(
                        emails = state.emails.map { it.copy(isFlagged = !currentlyFlagged) },
                    )
                }
            }.onFailure { err ->
                emitError(err, R.string.thread_error_update_flag)
            }
        }
    }

    fun unsubscribe(emailId: String) {
        if (_uiState.value.unsubscribingEmailId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(unsubscribingEmailId = emailId) }
            runSuspendCatching { mailRepository.unsubscribe(emailId) }
                .onSuccess { outcome ->
                    _uiState.update {
                        it.copy(
                            unsubscribingEmailId = null,
                            unsubscribedEmailIds = it.unsubscribedEmailIds + emailId,
                        )
                    }
                    when (outcome) {
                        is UnsubscribeOutcome.Done -> {
                            _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_unsubscribed))
                        }

                        is UnsubscribeOutcome.OpenInBrowser -> {
                            _events.tryEmit(ThreadEvent.OpenUrl(outcome.url))
                        }
                    }
                }.onFailure { err ->
                    _uiState.update { it.copy(unsubscribingEmailId = null) }
                    emitError(err, R.string.thread_error_unsubscribe)
                }
        }
    }

    fun answerCalendarInvite(
        emailId: String,
        answer: String,
    ) {
        if (emailId in _uiState.value.sendingInviteAnswers) return
        val email = _uiState.value.emails.firstOrNull { it.id == emailId } ?: return
        val ics = _uiState.value.bodies[emailId]?.calendar
        if (ics.isNullOrBlank()) {
            _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_invite_missing_organizer))
            return
        }
        val event = parseCalendarEvent(ics)
        val organizerEmail = event.organizerEmail
        if (!event.canReply || organizerEmail.isNullOrBlank()) {
            _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_invite_missing_organizer))
            return
        }
        val account =
            mailRepository.accounts.value.firstOrNull { it.id == email.accountId }
                ?: mailRepository.accounts.value.firstOrNull()
        if (account == null) {
            _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_invite_reply_failed))
            return
        }
        val attendeeName =
            settingsRepository.settings.value.accountNames[account.id]
                ?.takeIf { it.isNotBlank() }
                ?: account.displayName.takeIf { it.isNotBlank() }
        val itipReply =
            buildItipReply(
                event = event,
                partstat = answer,
                attendeeEmail = account.email,
                attendeeName = attendeeName,
            )
        if (itipReply == null) {
            _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_invite_missing_organizer))
            return
        }
        val draft =
            Draft(
                accountId = account.id,
                to = listOf(Address(name = event.organizerName, email = organizerEmail)),
                subject = buildItipReplySubject(event.summary, answer),
                bodyText =
                    buildItipReplyBodyText(
                        event = event,
                        partstat = answer,
                        attendeeLabel = attendeeName ?: account.email,
                    ),
                inReplyToEmailId = emailId,
                from = Address(name = attendeeName, email = account.email),
                calendar = itipReply,
            )

        viewModelScope.launch {
            _uiState.update {
                it.copy(sendingInviteAnswers = it.sendingInviteAnswers + (emailId to answer))
            }
            runSuspendCatching {
                mailRepository.send(draft)
            }.onSuccess {
                settingsRepository.setInviteAnswer(emailId, answer)
                _uiState.update {
                    it.copy(sendingInviteAnswers = it.sendingInviteAnswers - emailId)
                }
                _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_invite_reply_sent))
            }.onFailure { err ->
                _uiState.update {
                    it.copy(sendingInviteAnswers = it.sendingInviteAnswers - emailId)
                }
                emitError(err, R.string.thread_invite_reply_failed)
            }
        }
    }

    fun openMoveSheet() = _uiState.update { it.copy(activeSheet = ThreadSheet.MOVE) }

    fun openCategorySheet() = _uiState.update { it.copy(activeSheet = ThreadSheet.CATEGORY) }

    fun openRemindSheet() = _uiState.update { it.copy(activeSheet = ThreadSheet.REMIND) }

    fun openDeliveryCadenceSheet() {
        _uiState.update { it.copy(activeSheet = ThreadSheet.DELIVERY_CADENCE) }
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshStreamRules() }
        }
    }

    fun dismissSheet() = _uiState.update { it.copy(activeSheet = null) }

    fun scopeValueFor(scopeKind: StreamScopeKind): String? {
        val email = _uiState.value.latestEmail ?: return null
        return when (scopeKind) {
            StreamScopeKind.STREAM -> NotificationPolicy.canonicalStreamKey(email)
            StreamScopeKind.SENDER -> NotificationPolicy.senderEmailFor(email)
            StreamScopeKind.DOMAIN -> NotificationPolicy.senderDomainFor(NotificationPolicy.senderEmailFor(email))
            StreamScopeKind.CATEGORY -> NotificationPolicy.categoryScopeValue(_uiState.value.threadCategory)
        }
    }

    fun saveDeliveryCadence(
        scopeKind: StreamScopeKind,
        deliveryMode: DeliveryMode,
    ) {
        _uiState.update { it.copy(activeSheet = null) }
        val email = _uiState.value.latestEmail ?: return
        val scopeValue = scopeValueFor(scopeKind)?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setStreamRule(
                    accountId = email.accountId,
                    scopeKind = scopeKind,
                    scopeValue = scopeValue,
                    deliveryMode = deliveryMode,
                )
                if (deliveryMode == DeliveryMode.SCHEDULED_DIGEST) {
                    val currentSettings = settingsRepository.settings.value
                    val autoEnabled = !currentSettings.notificationDigestEnabled
                    if (autoEnabled) {
                        settingsRepository.setNotificationDigestEnabled(true)
                    }
                    val formattedTime =
                        NotificationPolicy.formatTime(
                            currentSettings.notificationDigestHour,
                            currentSettings.notificationDigestMinute,
                        )
                    autoEnabled to formattedTime
                } else {
                    null
                }
            }.onSuccess { digestInfo ->
                if (digestInfo != null) {
                    val (autoEnabled, formattedTime) = digestInfo
                    val messageRes =
                        if (autoEnabled) {
                            R.string.cadence_digest_auto_enabled
                        } else {
                            R.string.cadence_digest_saved_at_time
                        }
                    _events.tryEmit(ThreadEvent.ShowMessageRes(messageRes, formatArg = formattedTime))
                } else {
                    _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_cadence_saved))
                }
            }.onFailure { err ->
                emitError(err, R.string.thread_error_update_cadence)
            }
        }
    }

    fun resetDeliveryCadence(scopeKind: StreamScopeKind) {
        _uiState.update { it.copy(activeSheet = null) }
        val email = _uiState.value.latestEmail ?: return
        val scopeValue = scopeValueFor(scopeKind)?.takeIf { it.isNotBlank() } ?: return
        val matchingRule =
            mailRepository.streamRules.value.resolveEffectiveRule(
                accountId = email.accountId,
                scopeKind = scopeKind,
                scopeValue = scopeValue,
            )
        viewModelScope.launch {
            runSuspendCatching {
                if (matchingRule != null) {
                    mailRepository.deleteStreamRule(matchingRule.id)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_cadence_reset))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_update_cadence)
            }
        }
    }

    fun moveThread(destination: Destination) {
        val singleEmailId = activeFocusedEmailId()
        _uiState.update { it.copy(activeSheet = null) }
        viewModelScope.launch {
            runSuspendCatching {
                if (singleEmailId != null) {
                    mailRepository.moveEmailsWithUndo(
                        emailIds = listOf(singleEmailId),
                        fromMailboxId = mailboxId,
                        destination = destination,
                    )
                } else {
                    mailRepository.moveThreadWithUndo(mailboxId, threadId, destination)
                }
            }.onSuccess {
                _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MOVE))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_move)
            }
        }
    }

    suspend fun createMailboxAndMoveThread(
        accountId: String,
        name: String,
        parentMailboxId: String? = null,
    ): Result<Unit> {
        val singleEmailId = activeFocusedEmailId()
        val createdResult =
            runSuspendCatching {
                mailRepository.createMailbox(
                    accountId = accountId,
                    name = name,
                    parentMailboxId = parentMailboxId,
                )
            }
        val created = createdResult.getOrElse { return Result.failure(it) }
        _uiState.update { it.copy(activeSheet = null) }
        runSuspendCatching {
            if (singleEmailId != null) {
                mailRepository.moveEmailsWithUndo(
                    emailIds = listOf(singleEmailId),
                    fromMailboxId = mailboxId,
                    destination = Destination.Mailbox(created.id),
                )
            } else {
                mailRepository.moveThreadWithUndo(mailboxId, threadId, Destination.Mailbox(created.id))
            }
        }.onSuccess {
            _events.tryEmit(ThreadEvent.ActionCompleted(ThreadTriageAction.MOVE))
        }.onFailure { err ->
            emitError(err, R.string.thread_error_move)
        }
        return Result.success(Unit)
    }

    fun setSenderCategory(category: Category) {
        _uiState.update { it.copy(activeSheet = null) }
        val sender =
            _uiState.value.latestEmail
                ?.from
                ?.firstOrNull()
                ?.email ?: return
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setSenderCategory(sender, category)
            }.onSuccess {
                _uiState.update { it.copy(threadCategory = category) }
                _events.tryEmit(
                    ThreadEvent.ShowMessageRes(
                        resId = R.string.thread_sender_moved_to_category,
                        categoryArg = category,
                    ),
                )
            }.onFailure { err ->
                emitError(err, R.string.thread_error_update_category)
            }
        }
    }

    fun setReminder(remindAtEpochMillis: Double) {
        _uiState.update { it.copy(activeSheet = null) }
        val targetId = _uiState.value.latestEmail?.id ?: return
        val reminderKind = _uiState.value.reminder.reminderKind ?: ReminderKind.SNOOZE
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setReminder(targetId, remindAtEpochMillis, kind = reminderKind)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        reminder =
                            ThreadReminder(
                                remindAt = remindAtEpochMillis,
                                reminded = false,
                                reminderKind = reminderKind,
                            ),
                    )
                }
                _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_reminder_set))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_set_reminder)
            }
        }
    }

    fun clearReminder() {
        _uiState.update { it.copy(activeSheet = null) }
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.clearThreadReminders(threadId)
            }.onSuccess {
                _uiState.update { it.copy(reminder = ThreadReminder()) }
                _events.tryEmit(ThreadEvent.ShowMessageRes(R.string.thread_reminder_cleared))
            }.onFailure { err ->
                emitError(err, R.string.thread_error_clear_reminder)
            }
        }
    }

    fun exportSource(
        directory: String,
        emailId: String? = null,
    ) {
        if (exportSourceJob?.isActive == true || _uiState.value.isExportingSource) return
        val targetId = emailId ?: _uiState.value.latestEmail?.id ?: return
        _uiState.update { it.copy(isExportingSource = true) }
        exportSourceJob =
            viewModelScope.launch {
                try {
                    runSuspendCatching {
                        withContext(ioDispatcher) {
                            File(directory).mkdirs()
                            mailRepository.saveSource(targetId, directory)
                        }
                    }.onSuccess { path ->
                        _events.tryEmit(ThreadEvent.ShareSourceFile(path))
                    }.onFailure { err ->
                        emitError(err, R.string.thread_error_export_source)
                    }
                } finally {
                    _uiState.update { it.copy(isExportingSource = false) }
                }
            }
    }

    fun saveAllAttachments(
        emailId: String,
        exportToDownloads: AttachmentDownloadsExporter? = null,
    ) {
        val attachments =
            _uiState.value.bodies[emailId]
                ?.attachments
                .orEmpty()
        if (attachments.isEmpty()) return
        if (exportToDownloads != null) {
            resolvedBulkAttachmentExporter.exportEmailAttachments(
                emailId = emailId,
                attachments = attachments,
                exportToDownloads = exportToDownloads,
            )
        } else {
            resolvedBulkAttachmentExporter.exportEmailAttachments(
                emailId = emailId,
                attachments = attachments,
            )
        }
    }

    fun cancelSaveAllAttachments(emailId: String) {
        resolvedBulkAttachmentExporter.cancel(BulkAttachmentExportKey.Email(emailId))
    }

    fun retrySaveAllAttachments(emailId: String) {
        resolvedBulkAttachmentExporter.retryFailed(BulkAttachmentExportKey.Email(emailId))
    }

    fun printMessage(emailId: String) {
        val target = _uiState.value.emails.firstOrNull { it.id == emailId } ?: return
        val jobTitle = target.subject?.takeIf { it.isNotBlank() } ?: _uiState.value.subject
        printEmails(targetEmails = listOf(target), jobTitle = jobTitle)
    }

    fun printThread() {
        val state = _uiState.value
        if (state.emails.isEmpty()) return
        printEmails(targetEmails = state.emails, jobTitle = state.subject)
    }

    fun onPrintFinished() {
        _uiState.update { state ->
            if (state.isPreparingPrint) state.copy(isPreparingPrint = false) else state
        }
    }

    private fun printEmails(
        targetEmails: List<EmailSummary>,
        jobTitle: String,
    ) {
        if (printJob?.isActive == true || _uiState.value.isPreparingPrint) return
        _uiState.update { it.copy(isPreparingPrint = true) }

        printJob =
            viewModelScope.launch {
                val result =
                    try {
                        runSuspendCatching {
                            val resolvedBodies = _uiState.value.bodies.toMutableMap()
                            val fetchedBodies = mutableMapOf<String, RenderedBody>()
                            val fetchedMeta = mutableMapOf<String, PreparedBodyMeta>()
                            val fallbackSubject = _uiState.value.latestEmail?.subject

                            val missingEmails = targetEmails.filter { it.id !in resolvedBodies }
                            if (missingEmails.isNotEmpty()) {
                                val semaphore = Semaphore(PRINT_BODY_LOAD_PARALLELISM)
                                val fetchedEntries =
                                    coroutineScope {
                                        missingEmails
                                            .map { email ->
                                                async {
                                                    semaphore.withPermit {
                                                        val subject =
                                                            email.subject?.takeIf { it.isNotBlank() } ?: fallbackSubject
                                                        val prepared =
                                                            withTimeout(BODY_LOAD_TIMEOUT_MS) {
                                                                withContext(ioDispatcher) {
                                                                    fetchPreparedBody(email.id, subject)
                                                                }
                                                            }
                                                        email.id to prepared
                                                    }
                                                }
                                            }.awaitAll()
                                    }
                                for ((emailId, prepared) in fetchedEntries) {
                                    val (body, meta) = prepared
                                    resolvedBodies[emailId] = body
                                    fetchedBodies[emailId] = body
                                    fetchedMeta[emailId] = meta
                                }
                            }

                            if (fetchedBodies.isNotEmpty()) {
                                _uiState.update { state ->
                                    state.copy(
                                        bodies = state.bodies + fetchedBodies,
                                        bodyMeta = state.bodyMeta + fetchedMeta,
                                        bodyErrors = state.bodyErrors - fetchedBodies.keys,
                                    )
                                }
                            }

                            val currentSettings = settings.value
                            val allowedEmailIds = _uiState.value.remoteImagesAllowedIds
                            val printableMessages =
                                targetEmails.map { email ->
                                    val body = resolvedBodies.getValue(email.id)
                                    val messageAllowsRemoteImages =
                                        currentSettings.loadRemoteImages ||
                                            email.id in allowedEmailIds ||
                                            SettingsRepository
                                                .normalizeAllowedRemoteImageSender(
                                                    email.from
                                                        .firstOrNull()
                                                        ?.email
                                                        .orEmpty(),
                                                )?.let { it in currentSettings.allowedRemoteImageSenders } == true
                                    PrintableMessage(
                                        subject = email.subject?.takeIf { it.isNotBlank() } ?: jobTitle,
                                        from = email.from,
                                        to = email.to,
                                        cc = email.cc,
                                        receivedAt = email.receivedAt,
                                        htmlBody = body.html,
                                        textBody = body.text,
                                        attachments = body.attachments,
                                        allowRemoteImages = messageAllowsRemoteImages,
                                    )
                                }

                            ThreadEvent.PrintDocument(
                                jobTitle = jobTitle,
                                messages = printableMessages,
                                allowRemoteImages = printableMessages.any { it.allowRemoteImages },
                            )
                        }
                    } catch (e: CancellationException) {
                        onPrintFinished()
                        throw e
                    }

                result
                    .onSuccess { printEvent ->
                        if (!_events.tryEmit(printEvent)) {
                            onPrintFinished()
                        }
                    }.onFailure { err ->
                        onPrintFinished()
                        emitError(err, R.string.thread_error_print)
                    }
            }
    }

    companion object {
        private const val TAG = "ThreadViewModel"
        const val BODY_LOAD_TIMEOUT_MS: Long = 15_000L
        const val PRINT_BODY_LOAD_PARALLELISM: Int = 4
        private const val FIND_BACKGROUND_BATCH_SIZE: Int = 8
        const val MAX_AUTO_EXPANDED_UNREAD: Int = 5
        const val MIN_FOLDED_READ_RUN: Int = 3

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            threadId: String,
            mailboxId: String,
            focusedEmailId: String? = null,
            initiallyActive: Boolean = true,
            bulkAttachmentExporter: BulkAttachmentExporter? = null,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    ThreadViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        threadId = threadId,
                        mailboxId = mailboxId,
                        focusedEmailId = focusedEmailId,
                        initiallyActive = initiallyActive,
                        bulkAttachmentExporter = bulkAttachmentExporter,
                    )
                }
            }
    }
}

internal fun extractSearchableBodyText(body: RenderedBody): String {
    val html = body.html
    if (!html.isNullOrBlank()) {
        val stripped = HtmlPlainText.stripToPlainText(html)
        if (stripped.isNotBlank()) {
            return stripped
        }
    }
    return body.text
}

internal fun countBodyFindMatches(
    body: RenderedBody,
    query: String,
): Int {
    if (query.isBlank()) return 0
    val searchable = extractSearchableBodyText(body)
    if (searchable.isEmpty()) return 0
    return findMatchRanges(searchable, query).size
}
