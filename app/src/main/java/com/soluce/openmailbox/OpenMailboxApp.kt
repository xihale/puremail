package com.soluce.openmailbox

import android.app.Application
import com.soluce.openmailbox.data.AppContainer
import com.soluce.openmailbox.data.DefaultAppContainer
import com.soluce.openmailbox.push.PushPreferences
import com.soluce.openmailbox.push.PushService
import kotlinx.coroutines.launch

class OpenMailboxApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)
        container.notificationHelper.ensureChannels()
        container.syncScheduler.schedulePeriodicSync()

        container.applicationScope.launch {
            runCatching { container.mailRepository.boot() }
        }

        if (PushPreferences.isEnabled(this)) {
            runCatching { PushService.start(this) }
        }
    }
}
