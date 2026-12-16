package com.soluce.openmailbox

import android.app.Application
import com.soluce.openmailbox.data.AppContainer
import com.soluce.openmailbox.data.DefaultAppContainer
import com.soluce.openmailbox.push.PushPreferences
import com.soluce.openmailbox.push.PushService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class OpenMailboxApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)

        // Boot native mail core and unlock credentials off the Main thread.
        container.applicationScope.launch(Dispatchers.IO) {
            runCatching { container.mailRepository.boot() }
        }

        // Defer NotificationManager, WorkManager, and PushPreferences disk/IPC work off Main.
        container.applicationScope.launch(Dispatchers.IO) {
            runCatching { container.notificationHelper.ensureChannels() }
            runCatching { container.syncScheduler.schedulePeriodicSync() }
            if (PushPreferences.isEnabled(this@OpenMailboxApp)) {
                runCatching { PushService.start(this@OpenMailboxApp) }
            }
        }
    }
}
