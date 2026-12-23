package top.xihale.puremail.push

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.PureMailApp
import java.net.URI
import java.security.MessageDigest

/**
 * Standard UnifiedPush broadcast receiver (zero external connector library required).
 *
 * Handles UnifiedPush distributor lifecycle intents and triggers an immediate background
 * [SyncWorker] run upon receiving a valid zero-knowledge wake-up payload.
 *
 * Hardened against local app spoofing and wake-up DoS via:
 * - Per-install cryptographically random instance token persisted in [top.xihale.puremail.data.SecretStore]
 * - Distributor sender package validation on Android 14+ ([BroadcastReceiver.getSentFromPackage])
 * - Persisted cooldown and hourly wake-up budget surviving process restarts
 */
class UnifiedPushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? PureMailApp ?: return
        val token = intent.getStringExtra(UnifiedPushConnector.EXTRA_TOKEN)
        val senderPackage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            sentFromPackage
        } else {
            null
        }

        val pending = goAsync()
        scope.launch {
            try {
                val settingsRepo = app.container.settingsRepository
                withTimeoutOrNull(5_000L) {
                    settingsRepo.isLoaded.first { it }
                }
                val settings = settingsRepo.settings.value
                val expectedToken = app.container.secretStore.getUnifiedPushInstanceToken()
                val installedDistributors = if (senderPackage != null) {
                    UnifiedPushConnector.discoverDistributors(context.applicationContext)
                        .map { it.packageName }
                        .toSet()
                } else {
                    emptySet()
                }
                val trustedSender = isValidDistributorSender(
                    senderPackage = senderPackage,
                    expectedDistributorPackage = settings.unifiedPushDistributorPackage,
                    installedDistributorPackages = installedDistributors,
                )

                if (!isValidInstanceToken(token, expectedToken)) {
                    if (shouldMigrateLegacyToken(
                            receivedToken = token,
                            pushRelayEnabled = settings.pushRelayEnabled,
                            trustedSender = trustedSender,
                        )
                    ) {
                        val targetPkg = senderPackage
                            ?: settings.unifiedPushDistributorPackage.takeIf { it.isNotBlank() }
                        val newToken = app.container.secretStore.getOrCreateUnifiedPushInstanceToken()
                        val migratedPkg = migrateLegacyRegistration(
                            context = context.applicationContext,
                            distributorPackage = targetPkg,
                            instanceToken = newToken,
                        )
                        if (migratedPkg != null) {
                            settingsRepo.setUnifiedPushDistributorPackage(migratedPkg)
                            Log.w(
                                TAG,
                                "Ignoring legacy UnifiedPush broadcast ($action) with default token; " +
                                    "triggered re-registration with $migratedPkg using per-install token",
                            )
                        }
                    } else {
                        Log.w(TAG, "Ignoring UnifiedPush broadcast ($action) with invalid instance token")
                    }
                    return@launch
                }

                if (!trustedSender) {
                    Log.w(TAG, "Ignoring UnifiedPush broadcast ($action) from untrusted sender: $senderPackage")
                    return@launch
                }

                when (action) {
                    ACTION_NEW_ENDPOINT -> {
                        val endpoint = intent.getStringExtra(EXTRA_ENDPOINT)?.trim().orEmpty()
                        if (!isValidEndpointUrl(endpoint)) {
                            Log.w(TAG, "Ignoring UnifiedPush NEW_ENDPOINT with invalid URL")
                            return@launch
                        }
                        if (senderPackage != null && settings.unifiedPushDistributorPackage.isBlank()) {
                            settingsRepo.setUnifiedPushDistributorPackage(senderPackage)
                        }
                        settingsRepo.setUnifiedPushEndpoint(endpoint)
                        app.container.reconcileBackgroundSync(settingsRepo.settings.value)
                        if (settings.pushRelayEnabled && settings.pushRelayUrl.isNotBlank()) {
                            val relayToken = app.container.secretStore.getPushRelayToken().orEmpty()
                            val wakeupKey = app.container.secretStore.getOrCreateUnifiedPushWakeupKey()
                            val result = PushRelayClient().registerDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = relayToken,
                                endpoint = endpoint,
                                mode = settings.pushRelayMode,
                                wakeupKey = wakeupKey,
                            )
                            if (result is PushRelayResult.Failure) {
                                Log.w(
                                    TAG,
                                    "Failed to register UnifiedPush endpoint with relay " +
                                        "(reason=${result.reason}, status=${result.statusCode}, detail=${result.detail})",
                                )
                            }
                        } else {
                            Log.w(
                                TAG,
                                "Skipping relay registration for NEW_ENDPOINT: " +
                                    "enabled=${settings.pushRelayEnabled}, hasRelayUrl=${settings.pushRelayUrl.isNotBlank()}",
                            )
                        }
                    }

                    ACTION_MESSAGE -> {
                        if (!isRegisteredForWakeups(settings.pushRelayEnabled, settings.unifiedPushEndpoint)) {
                            Log.w(TAG, "Ignoring UnifiedPush MESSAGE: UnifiedPush not enabled/registered")
                            return@launch
                        }
                        val bytes = intent.getByteArrayExtra(EXTRA_BYTES_MESSAGE)
                        val textMessage = intent.getStringExtra(EXTRA_MESSAGE)
                        val wakeupKey = app.container.secretStore.getUnifiedPushWakeupKey()
                        val parsed = PushWakeupParser.parse(bytes, wakeupKey)
                            ?: textMessage?.let { PushWakeupParser.parse(it, wakeupKey) }
                        if (parsed == null) {
                            Log.w(
                                TAG,
                                "Ignoring UnifiedPush MESSAGE: rejected invalid or unauthenticated wake-up payload " +
                                    "(bytesLen=${bytes?.size ?: -1}, hasText=${!textMessage.isNullOrBlank()}, " +
                                    "wakeupKeyConfigured=${!wakeupKey.isNullOrBlank()})",
                            )
                        } else if (!getWakeupRateLimiter(context.applicationContext).tryAcquire()) {
                            Log.w(TAG, "Ignoring UnifiedPush MESSAGE: wake-up rate limited")
                        } else {
                            SyncWorker.enqueueImmediate(
                                context = context.applicationContext,
                                targetAccountId = parsed.accountId,
                                targetMailbox = parsed.mailbox,
                                targetUid = parsed.uid,
                            )
                        }
                    }

                    ACTION_UNREGISTERED -> {
                        val prevEndpoint = settings.unifiedPushEndpoint
                        settingsRepo.setUnifiedPushEndpoint("")
                        app.container.reconcileBackgroundSync(settingsRepo.settings.value)
                        if (settings.pushRelayUrl.isNotBlank() && prevEndpoint.isNotBlank()) {
                            val relayToken = app.container.secretStore.getPushRelayToken().orEmpty()
                            val result = PushRelayClient().unregisterDevice(
                                serverUrl = settings.pushRelayUrl,
                                token = relayToken,
                                endpoint = prevEndpoint,
                            )
                            if (result is PushRelayResult.Failure) {
                                Log.w(
                                    TAG,
                                    "Failed to unregister UnifiedPush endpoint from relay " +
                                        "(reason=${result.reason}, status=${result.statusCode}, detail=${result.detail})",
                                )
                            }
                        }
                    }

                    ACTION_REGISTRATION_FAILED -> {
                        val reason = intent.getStringExtra(EXTRA_MESSAGE)?.take(200).orEmpty()
                        Log.w(TAG, "UnifiedPush distributor reported REGISTRATION_FAILED ($reason)")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed handling UnifiedPush broadcast ($action)", e)
            } finally {
                pending.finish()
            }
        }
    }

    internal data class WakeupLimiterState(
        val lastAcceptedAtMs: Long = Long.MIN_VALUE,
        val windowStartMs: Long = Long.MIN_VALUE,
        val windowCount: Int = 0,
    )

    internal interface WakeupLimiterStore {
        fun load(): WakeupLimiterState
        fun save(state: WakeupLimiterState)
    }

    internal class InMemoryWakeupLimiterStore(
        initial: WakeupLimiterState = WakeupLimiterState(),
    ) : WakeupLimiterStore {
        private var state = initial

        override fun load(): WakeupLimiterState = state

        override fun save(state: WakeupLimiterState) {
            this.state = state
        }
    }

    internal class SharedPreferencesWakeupLimiterStore(
        context: Context,
        prefsName: String = WAKEUP_LIMITER_PREFS,
    ) : WakeupLimiterStore {
        private val prefs by lazy {
            context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        }

        override fun load(): WakeupLimiterState = WakeupLimiterState(
            lastAcceptedAtMs = prefs.getLong(KEY_LAST_ACCEPTED_AT_MS, Long.MIN_VALUE),
            windowStartMs = prefs.getLong(KEY_WINDOW_START_MS, Long.MIN_VALUE),
            windowCount = prefs.getInt(KEY_WINDOW_COUNT, 0),
        )

        override fun save(state: WakeupLimiterState) {
            prefs.edit()
                .putLong(KEY_LAST_ACCEPTED_AT_MS, state.lastAcceptedAtMs)
                .putLong(KEY_WINDOW_START_MS, state.windowStartMs)
                .putInt(KEY_WINDOW_COUNT, state.windowCount)
                .apply()
        }

        companion object {
            private const val WAKEUP_LIMITER_PREFS = "puremail_push_wakeup_limiter"
            private const val KEY_LAST_ACCEPTED_AT_MS = "last_accepted_at_ms"
            private const val KEY_WINDOW_START_MS = "window_start_ms"
            private const val KEY_WINDOW_COUNT = "window_count"
        }
    }

    internal class WakeupRateLimiter(
        private val minIntervalMs: Long = MIN_WAKEUP_INTERVAL_MS,
        private val maxWakeupsPerWindow: Int = MAX_WAKEUPS_PER_WINDOW,
        private val windowDurationMs: Long = WAKEUP_WINDOW_MS,
        private val clock: () -> Long = { System.currentTimeMillis() },
        private val store: WakeupLimiterStore = InMemoryWakeupLimiterStore(),
    ) {
        private val lock = Any()

        fun tryAcquire(): Boolean = synchronized(lock) {
            val now = clock()
            val current = store.load()

            if (current.lastAcceptedAtMs != Long.MIN_VALUE &&
                now >= current.lastAcceptedAtMs &&
                now - current.lastAcceptedAtMs < minIntervalMs
            ) {
                return false
            }

            val resetWindow = current.windowStartMs == Long.MIN_VALUE ||
                now < current.windowStartMs ||
                now - current.windowStartMs >= windowDurationMs

            val windowStart = if (resetWindow) now else current.windowStartMs
            val windowCount = if (resetWindow) 0 else current.windowCount

            if (windowCount >= maxWakeupsPerWindow) {
                return false
            }

            store.save(
                WakeupLimiterState(
                    lastAcceptedAtMs = now,
                    windowStartMs = windowStart,
                    windowCount = windowCount + 1,
                ),
            )
            true
        }
    }

    companion object {
        private const val TAG = "UnifiedPushReceiver"
        const val MIN_WAKEUP_INTERVAL_MS = 10_000L
        const val MAX_WAKEUPS_PER_WINDOW = 30
        const val WAKEUP_WINDOW_MS = 60 * 60 * 1_000L
        const val LEGACY_MIGRATION_COOLDOWN_MS = 60_000L

        const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"

        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_BYTES_MESSAGE = "bytesMessage"
        const val EXTRA_MESSAGE = "message"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val lastLegacyMigrationAtMs = java.util.concurrent.atomic.AtomicLong(0L)

        @Volatile
        private var persistedRateLimiter: WakeupRateLimiter? = null

        private fun getWakeupRateLimiter(context: Context): WakeupRateLimiter {
            persistedRateLimiter?.let { return it }
            return synchronized(this) {
                persistedRateLimiter ?: WakeupRateLimiter(
                    store = SharedPreferencesWakeupLimiterStore(context.applicationContext),
                ).also { persistedRateLimiter = it }
            }
        }

        /**
         * Registers PureMail with a UnifiedPush distributor using the per-install random
         * [instanceToken] instead of a public hardcoded constant.
         */
        fun registerDistributor(
            context: Context,
            instanceToken: String,
            distributorPackage: String? = null,
        ): String? {
            if (instanceToken.isBlank() || instanceToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN) {
                return null
            }
            val targetPkg = distributorPackage?.takeIf { it.isNotBlank() }
                ?: UnifiedPushConnector.discoverDistributors(context).firstOrNull()?.packageName
                ?: return null

            val dummyPending = PendingIntent.getBroadcast(
                context.applicationContext,
                0,
                Intent("top.xihale.puremail.UNIFIEDPUSH_AUTH").setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE,
            )

            val registerIntent = Intent(UnifiedPushConnector.ACTION_REGISTER).apply {
                setPackage(targetPkg)
                putExtra(UnifiedPushConnector.EXTRA_APPLICATION, context.packageName)
                putExtra(UnifiedPushConnector.EXTRA_TOKEN, instanceToken)
                putExtra(UnifiedPushConnector.EXTRA_PI, dummyPending)
            }
            context.applicationContext.sendBroadcast(registerIntent)
            return targetPkg
        }

        /**
         * Unregisters PureMail from the UnifiedPush distributor using the per-install random
         * [instanceToken].
         */
        fun unregisterDistributor(
            context: Context,
            instanceToken: String,
            distributorPackage: String? = null,
        ) {
            if (instanceToken.isBlank() || instanceToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN) return
            val targets = if (!distributorPackage.isNullOrBlank()) {
                listOf(distributorPackage)
            } else {
                UnifiedPushConnector.discoverDistributors(context).map { it.packageName }
            }
            for (pkg in targets) {
                val unregisterIntent = Intent(UnifiedPushConnector.ACTION_UNREGISTER).apply {
                    setPackage(pkg)
                    putExtra(UnifiedPushConnector.EXTRA_TOKEN, instanceToken)
                }
                context.applicationContext.sendBroadcast(unregisterIntent)
            }
        }

        internal fun isValidInstanceToken(
            receivedToken: String?,
            expectedToken: String?,
        ): Boolean {
            if (receivedToken.isNullOrBlank() || expectedToken.isNullOrBlank()) return false
            if (receivedToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN) return false
            if (expectedToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN) return false
            return MessageDigest.isEqual(
                receivedToken.toByteArray(Charsets.UTF_8),
                expectedToken.toByteArray(Charsets.UTF_8),
            )
        }

        internal fun isValidDistributorSender(
            senderPackage: String?,
            expectedDistributorPackage: String,
            installedDistributorPackages: Set<String>,
        ): Boolean {
            if (senderPackage == null) return true
            if (expectedDistributorPackage.isNotBlank()) {
                return senderPackage == expectedDistributorPackage
            }
            return senderPackage in installedDistributorPackages
        }

        /**
         * Validates a UnifiedPush endpoint URL received from a distributor.
         *
         * Unlike [PushRelayClient.validateServerUrl] (which forbids query strings for the relay
         * base URL), UnifiedPush distributors like ntfy require query parameters (e.g. `?up=1`).
         */
        internal fun isValidEndpointUrl(
            endpoint: String,
            allowLocalHttp: Boolean = BuildConfig.DEBUG,
        ): Boolean {
            val trimmed = endpoint.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            val allowedScheme = when (scheme) {
                "https" -> true
                "http" -> allowLocalHttp && host in LOCAL_DEV_HOSTS
                else -> false
            }
            if (!allowedScheme) return false
            if (!uri.rawUserInfo.isNullOrEmpty()) return false
            if (!uri.rawFragment.isNullOrEmpty()) return false
            return true
        }

        private val LOCAL_DEV_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2", "::1")

        internal fun shouldMigrateLegacyToken(
            receivedToken: String?,
            pushRelayEnabled: Boolean,
            trustedSender: Boolean,
        ): Boolean = pushRelayEnabled &&
            trustedSender &&
            receivedToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN

        /**
         * Migrates a distributor stuck on the legacy hardcoded `puremail-default` token to
         * the per-install random [instanceToken]. Rate-limited to prevent broadcast storms.
         */
        fun migrateLegacyRegistration(
            context: Context,
            distributorPackage: String?,
            instanceToken: String,
            nowMs: Long = System.currentTimeMillis(),
        ): String? {
            if (instanceToken.isBlank() || instanceToken == UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN) {
                return null
            }
            val prev = lastLegacyMigrationAtMs.get()
            if (prev != 0L && nowMs >= prev && nowMs - prev < LEGACY_MIGRATION_COOLDOWN_MS) {
                return null
            }
            if (!lastLegacyMigrationAtMs.compareAndSet(prev, nowMs)) {
                return null
            }
            UnifiedPushConnector.unregister(context, distributorPackage)
            return registerDistributor(context, instanceToken, distributorPackage)
        }

        internal fun isRegisteredForWakeups(
            pushRelayEnabled: Boolean,
            unifiedPushEndpoint: String,
        ): Boolean = pushRelayEnabled && unifiedPushEndpoint.isNotBlank()
    }
}
