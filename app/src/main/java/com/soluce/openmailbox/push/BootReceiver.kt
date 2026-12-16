package com.soluce.openmailbox.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restores background sync and [PushService] after device reboot or app update.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        SyncScheduler(context).schedulePeriodicSync()

        if (PushPreferences.isEnabled(context)) {
            try {
                PushService.start(context)
            } catch (_: IllegalStateException) {
                PushService.notifyStopped(context)
            }
        }
    }
}
