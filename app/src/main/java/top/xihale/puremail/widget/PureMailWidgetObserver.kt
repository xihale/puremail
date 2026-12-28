package top.xihale.puremail.widget

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings

/**
 * Centralizes reactive home screen widget observation for settings (App Lock and appearance)
 * and mailbox state changes so active widgets stay private and accurate across all sync modes.
 */
object PureMailWidgetObserver {
    const val COLD_START_DELAY_MS = 1_500L
    const val MAILBOX_DEBOUNCE_MS = 750L

    private data class WidgetSettingsKey(
        val appLockEnabled: Boolean,
        val dynamicColor: Boolean,
        val pureDark: Boolean,
        val timeFormat: TimeFormatPreference,
        val localeTag: String,
    ) {
        companion object {
            fun from(
                settings: UserSettings,
                localeTag: String,
            ) = WidgetSettingsKey(
                appLockEnabled = settings.appLockEnabled,
                dynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                timeFormat = settings.timeFormat,
                localeTag = localeTag,
            )
        }
    }

    @OptIn(FlowPreview::class)
    fun start(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
        settingsLoaded: StateFlow<Boolean>,
        settings: StateFlow<UserSettings>,
        isBooted: StateFlow<Boolean>,
        accounts: StateFlow<List<Account>>,
        mailboxes: StateFlow<List<Mailbox>>,
        mailboxChanges: SharedFlow<Set<String>>,
        newMailEvents: SharedFlow<List<NewMessage>>,
        requestUpdate: suspend () -> Unit,
        localeTag: StateFlow<String> = MutableStateFlow(""),
        coldStartDelayMs: Long = COLD_START_DELAY_MS,
        mailboxDebounceMs: Long = MAILBOX_DEBOUNCE_MS,
    ): List<Job> {
        // Observe security & display settings immediately without waiting for MailRepository boot
        // or the cold-start window so toggling App Lock or switching language refreshes widgets right away.
        val settingsJob =
            scope.launch(dispatcher) {
                settingsLoaded.first { it }
                var previousKey: WidgetSettingsKey? = null
                combine(settings, localeTag, WidgetSettingsKey::from)
                    .distinctUntilChanged()
                    .collect { key ->
                        val shouldUpdate = previousKey != null || key.appLockEnabled
                        previousKey = key
                        if (shouldUpdate) {
                            requestUpdate()
                        }
                    }
            }

        // Delay non-security mailbox flow collection past the cold-start window and debounce rapid
        // mailbox mutations to avoid widget IPC thrashing.
        val mailboxJob =
            scope.launch(dispatcher) {
                delay(coldStartDelayMs)
                val signals: Flow<Unit> =
                    merge(
                        isBooted
                            .filter { it }
                            .map { Unit },
                        accounts
                            .map { list -> list.map { it.id } }
                            .distinctUntilChanged()
                            .drop(1)
                            .map { Unit },
                        mailboxes
                            .map { list ->
                                list
                                    .asSequence()
                                    .filter { it.role == MailboxRole.INBOX }
                                    .map { it.id to it.unreadCount.coerceAtLeast(0) }
                                    .toList()
                            }.distinctUntilChanged()
                            .drop(1)
                            .map { Unit },
                        mailboxChanges.map { Unit },
                        newMailEvents.map { Unit },
                    )

                signals
                    .debounce(mailboxDebounceMs)
                    .collect {
                        if (!isBooted.value) return@collect
                        requestUpdate()
                    }
            }

        return listOf(settingsJob, mailboxJob)
    }
}
