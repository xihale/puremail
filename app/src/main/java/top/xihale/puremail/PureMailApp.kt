package top.xihale.puremail

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.DefaultAppContainer
import top.xihale.puremail.push.PushPreferences
import top.xihale.puremail.push.PushService
import top.xihale.puremail.system.PureMailShortcuts
import top.xihale.puremail.system.PureMailSyncTileService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class PureMailApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    private val deferredInitStarted = AtomicBoolean(false)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
            .build()

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)

        // Boot native mail core and unlock credentials off the Main thread.
        container.applicationScope.launch(Dispatchers.IO) {
            runCatching { container.mailRepository.boot() }
        }

        // Keep dynamic per-account compose shortcuts in sync with loaded accounts.
        container.applicationScope.launch(Dispatchers.IO) {
            combine(
                container.mailRepository.isBooted,
                container.mailRepository.accounts,
                container.settingsRepository.settings
                    .map { it.accountNames }
                    .distinctUntilChanged(),
            ) { isBooted, accounts, customNames ->
                Triple(isBooted, accounts, customNames)
            }.distinctUntilChanged().collect { (isBooted, accounts, customNames) ->
                if (!isBooted) return@collect
                PureMailShortcuts.updateAccountShortcuts(
                    context = this@PureMailApp,
                    accounts = accounts,
                    customNames = customNames,
                )
            }
        }

        // Refresh Quick Settings tile subtitle whenever Inbox unread counts or app-lock state change.
        container.applicationScope.launch(Dispatchers.IO) {
            combine(
                container.mailRepository.isBooted,
                container.mailRepository.mailboxes,
                container.settingsRepository.settings
                    .map { it.appLockEnabled }
                    .distinctUntilChanged(),
            ) { isBooted, mailboxes, appLockEnabled ->
                Triple(isBooted, mailboxes, appLockEnabled)
            }.distinctUntilChanged().collect { (isBooted, _, _) ->
                if (!isBooted) return@collect
                PureMailSyncTileService.requestListeningState(this@PureMailApp)
            }
        }
    }

    /**
     * Defers non-critical startup work (NotificationManager channels, periodic WorkManager sync,
     * and optional foreground push service) off the main thread after the first UI frame.
     */
    fun scheduleDeferredInit() {
        if (!deferredInitStarted.compareAndSet(false, true)) return
        container.applicationScope.launch(Dispatchers.IO) {
            runCatching { container.notificationHelper.ensureChannels() }
            runCatching { container.syncScheduler.schedulePeriodicSync() }
            if (PushPreferences.isEnabled(this@PureMailApp)) {
                runCatching { PushService.start(this@PureMailApp) }
            }
        }
    }
}
