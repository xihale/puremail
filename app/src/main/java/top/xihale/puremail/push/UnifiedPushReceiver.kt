package top.xihale.puremail.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.xihale.puremail.PureMailApp
import java.util.concurrent.atomic.AtomicLong

/**
 * Standard UnifiedPush broadcast receiver (zero external connector library required).
 *
 * Handles UnifiedPush distributor lifecycle intents and triggers an immediate background
 * [SyncWorker] run upon receiving a valid zero-knowledge wake-up payload.
 */
class UnifiedPushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? PureMailApp ?: return
        val token = intent.getStringExtra(UnifiedPushConnector.EXTRA_TOKEN)

        if (!isValidInstanceToken(token)) {
            Log.w(TAG, "Ignoring UnifiedPush broadcast ($action) with invalid instance token")
            return
        }

        when (action) {
            ACTION_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT)?.trim().orEmpty()
                if (!isValidEndpointUrl(endpoint)) {
                    Log.w(TAG, "Ignoring UnifiedPush NEW_ENDPOINT with invalid URL")
                    return
                }
                val pending = goAsync()
                scope.launch {
                    try {
                        val settingsRepo = app.container.settingsRepository
                        settingsRepo.setUnifiedPushEndpoint(endpoint)
                        val settings = settingsRepo.settings.value
                        if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                            val relayToken = app.container.secretStore.getPushRelayToken().orEmpty()
                            PushRelayClient().registerDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = relayToken,
                                endpoint = endpoint,
                                mode = settings.pushRelayMode,
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed handling UnifiedPush NEW_ENDPOINT", e)
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_MESSAGE -> {
                val settings = app.container.settingsRepository.settings.value
                if (!isRegisteredForWakeups(settings.pushRelayEnabled, settings.unifiedPushEndpoint)) {
                    Log.w(TAG, "Ignoring UnifiedPush MESSAGE: UnifiedPush not enabled/registered")
                    return
                }
                val bytes = intent.getByteArrayExtra(EXTRA_BYTES_MESSAGE)
                val parsed = PushWakeupParser.parse(bytes)
                    ?: intent.getStringExtra(EXTRA_MESSAGE)?.let { PushWakeupParser.parse(it) }
                if (parsed != null && wakeupRateLimiter.tryAcquire()) {
                    SyncWorker.enqueueImmediate(context.applicationContext)
                }
            }

            ACTION_UNREGISTERED -> {
                val pending = goAsync()
                scope.launch {
                    try {
                        val settingsRepo = app.container.settingsRepository
                        val settings = settingsRepo.settings.value
                        val prevEndpoint = settings.unifiedPushEndpoint
                        settingsRepo.setUnifiedPushEndpoint("")
                        if (settings.pushRelayUrl.isNotBlank() && prevEndpoint.isNotBlank()) {
                            val relayToken = app.container.secretStore.getPushRelayToken().orEmpty()
                            PushRelayClient().unregisterDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = relayToken,
                                endpoint = prevEndpoint,
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed handling UnifiedPush UNREGISTERED", e)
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

    internal class WakeupRateLimiter(
        private val minIntervalMs: Long = MIN_WAKEUP_INTERVAL_MS,
        private val clock: () -> Long = { System.currentTimeMillis() },
    ) {
        private val lastAcceptedAtMs = AtomicLong(Long.MIN_VALUE)

        fun tryAcquire(): Boolean {
            val now = clock()
            while (true) {
                val prev = lastAcceptedAtMs.get()
                if (prev != Long.MIN_VALUE && now - prev < minIntervalMs) {
                    return false
                }
                if (lastAcceptedAtMs.compareAndSet(prev, now)) {
                    return true
                }
            }
        }
    }

    companion object {
        private const val TAG = "UnifiedPushReceiver"
        const val MIN_WAKEUP_INTERVAL_MS = 10_000L

        const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"

        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_BYTES_MESSAGE = "bytesMessage"
        const val EXTRA_MESSAGE = "message"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val wakeupRateLimiter = WakeupRateLimiter()

        internal fun isValidInstanceToken(token: String?): Boolean =
            token == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN

        internal fun isValidEndpointUrl(endpoint: String): Boolean =
            endpoint.isNotBlank() && PushRelayClient.validateServerUrl(endpoint) != null

        internal fun isRegisteredForWakeups(
            pushRelayEnabled: Boolean,
            unifiedPushEndpoint: String,
        ): Boolean = pushRelayEnabled && unifiedPushEndpoint.isNotBlank()
    }
}
