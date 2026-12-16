package top.xihale.puremail.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.xihale.puremail.PureMailApp

/**
 * Standard UnifiedPush broadcast receiver (zero external connector library required).
 *
 * Handles UnifiedPush distributor lifecycle intents and triggers an immediate background
 * [SyncWorker] run upon receiving a valid zero-knowledge wake-up payload.
 */
class UnifiedPushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? PureMailApp

        when (action) {
            ACTION_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT)?.trim().orEmpty()
                if (endpoint.isEmpty() || app == null) return
                val pending = goAsync()
                scope.launch {
                    try {
                        val settingsRepo = app.container.settingsRepository
                        settingsRepo.setUnifiedPushEndpoint(endpoint)
                        val settings = settingsRepo.settings.value
                        if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                            val token = app.container.secretStore.getPushRelayToken().orEmpty()
                            PushRelayClient().registerDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = token,
                                endpoint = endpoint,
                                mode = settings.pushRelayMode,
                            )
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_MESSAGE -> {
                val bytes = intent.getByteArrayExtra(EXTRA_BYTES_MESSAGE)
                val parsed = PushWakeupParser.parse(bytes)
                    ?: intent.getStringExtra(EXTRA_MESSAGE)?.let { PushWakeupParser.parse(it) }
                if (parsed != null) {
                    SyncWorker.enqueueImmediate(context.applicationContext)
                }
            }

            ACTION_UNREGISTERED -> {
                if (app == null) return
                val pending = goAsync()
                scope.launch {
                    try {
                        val settingsRepo = app.container.settingsRepository
                        val settings = settingsRepo.settings.value
                        val prevEndpoint = settings.unifiedPushEndpoint
                        settingsRepo.setUnifiedPushEndpoint("")
                        if (settings.pushRelayUrl.isNotBlank() && prevEndpoint.isNotBlank()) {
                            val token = app.container.secretStore.getPushRelayToken().orEmpty()
                            PushRelayClient().unregisterDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = token,
                                endpoint = prevEndpoint,
                            )
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_REGISTRATION_FAILED -> {
                // Distributor reported failure; keep existing state and let user retry from settings.
            }
        }
    }

    companion object {
        const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"

        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_BYTES_MESSAGE = "bytesMessage"
        const val EXTRA_MESSAGE = "message"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
