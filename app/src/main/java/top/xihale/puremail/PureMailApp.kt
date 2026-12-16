package top.xihale.puremail

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.DefaultAppContainer
import top.xihale.puremail.push.PushPreferences
import top.xihale.puremail.push.PushService
import kotlinx.coroutines.Dispatchers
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
