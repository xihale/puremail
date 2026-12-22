package top.xihale.puremail.feature.outbox

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import top.xihale.puremail.util.runSuspendCatching

data class OutboxSnackbarEvent(
    @StringRes val messageResId: Int,
    val detail: String? = null,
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
                }
                .onFailure { err ->
                    _snackbarEvents.tryEmit(
                        OutboxSnackbarEvent(R.string.outbox_snackbar_action_failed, err.message),
                    )
                }
            setBusy(opId, false)
        }
    }

    fun retryAll() {
        val targets = outboxMessages.value
            .filter { it.status == OutboxStatus.FAILED && !it.inFlight && it.id !in _busyOpIds.value }
            .map { it.id }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            targets.forEach { setBusy(it, true) }
            var anyFailed = false
            for (opId in targets) {
                runSuspendCatching { mailRepository.retryOutboxMessage(opId) }
                    .onFailure { anyFailed = true }
                setBusy(opId, false)
            }
            _snackbarEvents.tryEmit(
                OutboxSnackbarEvent(
                    if (anyFailed) R.string.outbox_snackbar_action_failed else R.string.outbox_snackbar_retrying_all,
                ),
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
                }
                .onFailure { err ->
                    _snackbarEvents.tryEmit(
                        OutboxSnackbarEvent(R.string.outbox_snackbar_action_failed, err.message),
                    )
                }
            setBusy(opId, false)
        }
    }

    fun edit(opId: String, attachmentDir: String, onDraftLoaded: (Draft) -> Unit) {
        if (opId in _busyOpIds.value) return
        viewModelScope.launch {
            setBusy(opId, true)
            runSuspendCatching { mailRepository.editOutboxMessage(opId, attachmentDir) }
                .onSuccess { draft ->
                    setBusy(opId, false)
                    onDraftLoaded(draft)
                }
                .onFailure { err ->
                    setBusy(opId, false)
                    _snackbarEvents.tryEmit(
                        OutboxSnackbarEvent(R.string.outbox_snackbar_action_failed, err.message),
                    )
                }
        }
    }

    private fun setBusy(opId: String, busy: Boolean) {
        _busyOpIds.update { current ->
            if (busy) current + opId else current - opId
        }
    }

    class Factory(
        private val mailRepository: MailRepository,
        private val settingsRepository: SettingsRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OutboxViewModel(mailRepository, settingsRepository) as T
        }
    }
}
