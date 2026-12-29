package top.xihale.puremail.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UndoEntry
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.push.NotificationPolicy
import top.xihale.puremail.util.UserFacingError
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

@Immutable
data class BurstDigestUiState(
    val loadState: DigestLoadState = DigestLoadState.Loading,
    val isLoading: Boolean = true,
    val bundle: InboxListItem.BurstBundle? = null,
    val streamLabel: String = "",
    val windowStart: Double = 0.0,
    val windowEnd: Double = 0.0,
    val hasStreamControls: Boolean = false,
    val currentCadence: DeliveryMode = DeliveryMode.BURST_COALESCED,
) {
    val memberThreads: List<ThreadSummary>
        get() = bundle?.threads.orEmpty()

    val unreadCount: Int
        get() = memberThreads.count { it.unreadCount > 0 }
}

sealed interface BurstDigestRetryAction {
    data class MarkAllRead(
        val undoMessage: String,
    ) : BurstDigestRetryAction

    data class ArchiveBundle(
        val undoMessage: String,
        val showBackButton: Boolean,
    ) : BurstDigestRetryAction

    data class SaveCadence(
        val deliveryMode: DeliveryMode,
    ) : BurstDigestRetryAction

    data class Unbundle(
        val undoMessage: String,
    ) : BurstDigestRetryAction
}

sealed interface BurstDigestEvent {
    data object Dismiss : BurstDigestEvent

    data object BundleDissolved : BurstDigestEvent

    data object HapticConfirm : BurstDigestEvent

    data object HapticSegmentTick : BurstDigestEvent

    data class ShowSnackbarRes(
        @StringRes val messageRes: Int,
        val formatArg: String? = null,
    ) : BurstDigestEvent

    data class ShowError(
        val error: UserFacingError,
        val retryAction: BurstDigestRetryAction? = null,
    ) : BurstDigestEvent
}

class BurstDigestViewModel(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    val accountId: String,
    val mailboxId: String,
    val streamKey: String,
    val bundleId: String,
    val category: Category? = null,
    private val initialStreamLabel: String = "",
    private val initialWindowStart: Double = 0.0,
    private val initialWindowEnd: Double = 0.0,
    private val initialMemberThreadIds: List<String> = emptyList(),
    private val ioDispatcher: CoroutineDispatcher = mailRepository.ioDispatcher,
) : ViewModel() {
    private val retryTriggers = MutableStateFlow(0)

    private val _uiState =
        MutableStateFlow(
            BurstDigestUiState(
                loadState = DigestLoadState.Loading,
                isLoading = true,
                bundle = null,
                streamLabel = initialStreamLabel.ifBlank { streamKey },
                windowStart = initialWindowStart,
                windowEnd = initialWindowEnd,
                hasStreamControls = shouldShowDigestOverflowMenu(streamKey),
                currentCadence =
                    resolveBurstDigestCadence(
                        accountId = accountId,
                        streamKey = streamKey,
                        rules = mailRepository.streamRules.value,
                    ),
            ),
        )
    val uiState: StateFlow<BurstDigestUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<BurstDigestEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BurstDigestEvent> = _events.asSharedFlow()

    val settings: StateFlow<UserSettings> = settingsRepository.settings
    val streamRules: StateFlow<List<StreamRule>> = mailRepository.streamRules
    val activeUndo: StateFlow<UndoEntry?> = mailRepository.undoManager.activeEntry

    init {
        viewModelScope.launch {
            observeDigestLoadState(
                mailRepository = mailRepository,
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                bundleId = bundleId,
                category = category,
                memberThreadIds = initialMemberThreadIds,
                fallbackStreamLabel = initialStreamLabel,
                fallbackWindowStart = initialWindowStart,
                fallbackWindowEnd = initialWindowEnd,
                retryTriggers = retryTriggers,
            ).collect { loadState ->
                when (loadState) {
                    DigestLoadState.Loading -> {
                        _uiState.update { current ->
                            current.copy(
                                loadState = loadState,
                                isLoading = true,
                            )
                        }
                    }

                    is DigestLoadState.Error -> {
                        _uiState.update { current ->
                            current.copy(
                                loadState = loadState,
                                isLoading = false,
                                bundle = null,
                            )
                        }
                    }

                    is DigestLoadState.Loaded -> {
                        val bundle = loadState.bundle
                        _uiState.update { current ->
                            current.copy(
                                loadState = loadState,
                                isLoading = false,
                                bundle = bundle,
                                streamLabel =
                                    bundle?.streamLabel?.takeIf { it.isNotBlank() }
                                        ?: initialStreamLabel.ifBlank { streamKey },
                                windowStart = bundle?.windowStart ?: initialWindowStart,
                                windowEnd = bundle?.windowEnd ?: initialWindowEnd,
                            )
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            mailRepository.streamRules.collect { rules ->
                val resolved =
                    resolveBurstDigestCadence(
                        accountId = accountId,
                        streamKey = streamKey,
                        rules = rules,
                    )
                _uiState.update { current ->
                    if (current.currentCadence == resolved) current else current.copy(currentCadence = resolved)
                }
            }
        }
        refreshStreamRules()
    }

    fun retryLoad() {
        retryTriggers.value += 1
    }

    fun refreshStreamRules() {
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshStreamRules() }
        }
    }

    fun markAllRead(undoMessage: String) {
        val targets = _uiState.value.memberThreads.filter { it.unreadCount > 0 }
        if (targets.isEmpty()) return
        val conversationView = settingsRepository.settings.value.conversationView
        viewModelScope.launch {
            runSuspendCatching {
                if (conversationView) {
                    mailRepository.setThreadsKeywordsWithUndo(
                        threads = targets,
                        add = listOf(Keyword.SEEN),
                        undoMessage = undoMessage,
                    )
                } else {
                    mailRepository.setEmailsKeywordsWithUndo(
                        emailIds = targets.map { it.latest.id }.distinct(),
                        add = listOf(Keyword.SEEN),
                        undoMessage = undoMessage,
                    )
                }
            }.onSuccess {
                _events.tryEmit(BurstDigestEvent.HapticConfirm)
            }.onFailure { err ->
                _events.tryEmit(
                    BurstDigestEvent.ShowError(
                        error = UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                        retryAction = BurstDigestRetryAction.MarkAllRead(undoMessage),
                    ),
                )
            }
        }
    }

    fun archiveBundle(
        undoMessage: String,
        showBackButton: Boolean,
    ) {
        val targets = _uiState.value.memberThreads
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val outcome =
                BurstDigestActions.archiveBundle(
                    mailRepository = mailRepository,
                    memberThreads = targets,
                    archiveUndoMessage = undoMessage,
                    showBackButton = showBackButton,
                    onConfirmHaptic = { _events.tryEmit(BurstDigestEvent.HapticConfirm) },
                    onBack = { _events.tryEmit(BurstDigestEvent.Dismiss) },
                    onClearThreads = {},
                    conversationView = settingsRepository.settings.value.conversationView,
                )
            if (outcome is BurstDigestActionOutcome.Failure) {
                _events.tryEmit(
                    BurstDigestEvent.ShowError(
                        error = outcome.error,
                        retryAction = BurstDigestRetryAction.ArchiveBundle(undoMessage, showBackButton),
                    ),
                )
            }
        }
    }

    fun saveCadence(deliveryMode: DeliveryMode) {
        viewModelScope.launch {
            val outcome =
                BurstDigestActions.saveCadence(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    accountId = accountId,
                    streamKey = streamKey,
                    deliveryMode = deliveryMode,
                    onConfirmHaptic = { _events.tryEmit(BurstDigestEvent.HapticConfirm) },
                    onBundleDissolved = { _events.tryEmit(BurstDigestEvent.BundleDissolved) },
                )
            when (outcome) {
                is BurstDigestActionOutcome.Success -> {
                    if (deliveryMode == DeliveryMode.SCHEDULED_DIGEST) {
                        val currentSettings = settingsRepository.settings.value
                        val formattedTime =
                            NotificationPolicy.formatTime(
                                currentSettings.notificationDigestHour,
                                currentSettings.notificationDigestMinute,
                            )
                        val messageRes =
                            if (outcome.digestAutoEnabled) {
                                R.string.cadence_digest_auto_enabled
                            } else {
                                R.string.cadence_digest_saved_at_time
                            }
                        _events.tryEmit(BurstDigestEvent.ShowSnackbarRes(messageRes, formatArg = formattedTime))
                    } else if (deliveryMode != DeliveryMode.INSTANT) {
                        _events.tryEmit(BurstDigestEvent.ShowSnackbarRes(R.string.burst_cadence_updated))
                    }
                }

                is BurstDigestActionOutcome.Failure -> {
                    _events.tryEmit(
                        BurstDigestEvent.ShowError(
                            error = outcome.error,
                            retryAction = BurstDigestRetryAction.SaveCadence(deliveryMode),
                        ),
                    )
                }
            }
        }
    }

    fun unbundle(undoMessage: String = MailboxViewModel.DEFAULT_UNBUNDLE_UNDO_MESSAGE) {
        viewModelScope.launch {
            val outcome =
                BurstDigestActions.unbundle(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    accountId = accountId,
                    mailboxId = mailboxId,
                    streamKey = streamKey,
                    undoMessage = undoMessage,
                    onSegmentHaptic = { _events.tryEmit(BurstDigestEvent.HapticSegmentTick) },
                    onBundleDissolved = { _events.tryEmit(BurstDigestEvent.BundleDissolved) },
                )
            if (outcome is BurstDigestActionOutcome.Failure) {
                _events.tryEmit(
                    BurstDigestEvent.ShowError(
                        error = outcome.error,
                        retryAction = BurstDigestRetryAction.Unbundle(undoMessage),
                    ),
                )
            }
        }
    }

    fun undoLastAction() {
        viewModelScope.launch {
            runSuspendCatching {
                withContext(ioDispatcher) { mailRepository.undoManager.undo() }
            }.onFailure { err ->
                _events.tryEmit(
                    BurstDigestEvent.ShowError(
                        error = UserFacingErrorMapper.map(err, fallbackRes = R.string.error_unknown),
                        retryAction = null,
                    ),
                )
            }
        }
    }

    fun dismissUndo() {
        mailRepository.undoManager.dismiss()
    }

    fun retry(action: BurstDigestRetryAction) {
        when (action) {
            is BurstDigestRetryAction.MarkAllRead -> markAllRead(action.undoMessage)
            is BurstDigestRetryAction.ArchiveBundle -> archiveBundle(action.undoMessage, action.showBackButton)
            is BurstDigestRetryAction.SaveCadence -> saveCadence(action.deliveryMode)
            is BurstDigestRetryAction.Unbundle -> unbundle(action.undoMessage)
        }
    }

    companion object {
        fun viewModelKey(
            accountId: String,
            mailboxId: String,
            streamKey: String,
            bundleId: String,
            category: Category? = null,
        ): String = "burst_digest_${accountId}_${mailboxId}_${streamKey}_${bundleId}_${category?.name.orEmpty()}"

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
            accountId: String,
            mailboxId: String,
            streamKey: String,
            bundleId: String,
            category: Category? = null,
            initialStreamLabel: String = "",
            initialWindowStart: Double = 0.0,
            initialWindowEnd: Double = 0.0,
            initialMemberThreadIds: List<String> = emptyList(),
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    BurstDigestViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        accountId = accountId,
                        mailboxId = mailboxId,
                        streamKey = streamKey,
                        bundleId = bundleId,
                        category = category,
                        initialStreamLabel = initialStreamLabel,
                        initialWindowStart = initialWindowStart,
                        initialWindowEnd = initialWindowEnd,
                        initialMemberThreadIds = initialMemberThreadIds,
                    )
                }
            }
    }
}
