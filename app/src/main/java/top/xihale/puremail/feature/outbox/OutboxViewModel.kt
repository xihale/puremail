package top.xihale.puremail.feature.outbox

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching

data class OutboxSnackbarEvent(
    @param:StringRes val messageResId: Int,
)

class OutboxViewModel(
    private val mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {
    val outboxMessages: StateFlow<List<OutboxMessage>> = mailRepository.outboxMessages
    val accounts: StateFlow<List<Account>> = mailRepository.accounts
    val settings: StateFlow<UserSettings> = settingsRepository.settings

    private val _busyOpIds = MutableStateFlow<Set<String>>(emptySet())
    val busyOpIds: StateFlow<Set<String>> = _busyOpIds.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<OutboxSnackbarEvent>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<OutboxSnackbarEvent> = _snackbarEvents.asSharedFlow()

    init {
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshOutbox() }
        }
    }

    fun retry(opId: String) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.retryOutboxMessage(opId) }
                .onSuccess {
                    _snackbarEvents.tryEmit(OutboxSnackbarEvent(R.string.outbox_snackbar_retrying))
                }.onFailure { err ->
                    reportActionFailure("retry", err)
                }
            setBusy(opId, false)
        }
    }

    fun retryAll() {
        val targets =
            outboxMessages.value
                .filter { it.status == OutboxStatus.FAILED && !it.inFlight && it.id !in _busyOpIds.value }
                .map { it.id }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            targets.forEach { setBusy(it, true) }
            var firstError: Throwable? = null
            for (opId in targets) {
                runSuspendCatching { mailRepository.retryOutboxMessage(opId) }
                    .onFailure { err ->
                        if (firstError == null) firstError = err
                        Log.w(
                            TAG,
                            "Outbox retryAll failed for $opId: ${UserFacingErrorMapper.sanitizeDiagnostic(err.message)}",
                        )
                    }
                setBusy(opId, false)
            }
            val failedRes =
                firstError?.let { err ->
                    UserFacingErrorMapper.map(err, fallbackRes = R.string.outbox_snackbar_action_failed).messageRes
                }
            _snackbarEvents.tryEmit(
                OutboxSnackbarEvent(failedRes ?: R.string.outbox_snackbar_retrying_all),
            )
        }
    }

    fun cancel(opId: String) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.cancelOutboxMessage(opId) }
                .onSuccess {
                    _snackbarEvents.tryEmit(OutboxSnackbarEvent(R.string.outbox_snackbar_cancelled))
                }.onFailure { err ->
                    reportActionFailure("cancel", err)
                }
            setBusy(opId, false)
        }
    }

    fun reschedule(
        opId: String,
        scheduledAtMillis: Long,
    ) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.rescheduleOutboxMessage(opId, scheduledAtMillis) }
                .onSuccess {
                    _snackbarEvents.tryEmit(OutboxSnackbarEvent(R.string.outbox_snackbar_rescheduled))
                }.onFailure { err ->
                    reportActionFailure("reschedule", err)
                }
            setBusy(opId, false)
        }
    }

    fun cancelScheduledToDraft(
        opId: String,
        attachmentDir: String,
    ) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.cancelScheduledSend(opId, attachmentDir) }
                .onSuccess {
                    _snackbarEvents.tryEmit(OutboxSnackbarEvent(R.string.outbox_snackbar_moved_to_drafts))
                }.onFailure { err ->
                    reportActionFailure("cancelScheduledToDraft", err)
                }
            setBusy(opId, false)
        }
    }

    fun edit(
        opId: String,
        attachmentDir: String,
        onDraftLoaded: (opId: String, draft: Draft) -> Unit,
    ) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.editOutboxMessage(opId, attachmentDir) }
                .onSuccess { draft ->
                    setBusy(opId, false)
                    onDraftLoaded(opId, draft)
                }.onFailure { err ->
                    setBusy(opId, false)
                    reportActionFailure("edit", err)
                }
        }
    }

    private fun reportActionFailure(
        action: String,
        err: Throwable,
    ) {
        val mapped = UserFacingErrorMapper.map(err, fallbackRes = R.string.outbox_snackbar_action_failed)
        Log.w(
            TAG,
            "Outbox $action failed: ${mapped.diagnosticDetail ?: UserFacingErrorMapper.sanitizeDiagnostic(err.message)}",
        )
        _snackbarEvents.tryEmit(OutboxSnackbarEvent(mapped.messageRes))
    }

    private fun setBusy(
        opId: String,
        busy: Boolean,
    ) {
        _busyOpIds.update { current ->
            if (busy) current + opId else current - opId
        }
    }

    companion object {
        private const val TAG = "OutboxViewModel"

        fun factory(
            mailRepository: MailRepository,
            settingsRepository: SettingsRepository,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    OutboxViewModel(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                    )
                }
            }
    }
}
