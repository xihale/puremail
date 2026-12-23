package top.xihale.puremail.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.data.UserSettings

/**
 * Restores the single configured background sync / push mode after device reboot or app update.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val app = context.applicationContext as? PureMailApp ?: return
        val pending = goAsync()
        scope.launch {
            try {
                val container = app.container
                withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                    container.settingsRepository.isLoaded.first { it }
                }
                val settings = container.settingsRepository.settings.value
                if (shouldMigrateLegacyRegistrationOnUpgrade(
                        action = action,
                        settings = settings,
                        existingInstanceToken = container.secretStore.getUnifiedPushInstanceToken(),
                    )
                ) {
                    val newToken = container.secretStore.getOrCreateUnifiedPushInstanceToken()
                    val pkg = UnifiedPushReceiver.migrateLegacyRegistration(
                        context = context.applicationContext,
                        distributorPackage = settings.unifiedPushDistributorPackage.takeIf { it.isNotBlank() },
                        instanceToken = newToken,
                    )
                    if (pkg != null) {
                        container.settingsRepository.setUnifiedPushDistributorPackage(pkg)
                    }
                }
                if (settings.setupGuideCompleted) {
                    container.reconcileBackgroundSync(settings)
                    if (settings.notificationsEnabled && !settings.notificationDigestEnabled) {
                        val hasDigest = runCatching {
                            if (!container.mailRepository.isBooted.value) {
                                container.mailRepository.boot(prefetchUi = false)
                            }
                            container.mailRepository.hasScheduledDigestActivity()
                        }.getOrDefault(false)
                        if (hasDigest) {
                            container.syncScheduler.reconcileDigestSchedule(
                                settings = settings,
                                hasDigestStreams = true,
                            )
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val SETTINGS_LOAD_TIMEOUT_MS = 5_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun shouldMigrateLegacyRegistrationOnUpgrade(
            action: String,
            settings: UserSettings,
            existingInstanceToken: String?,
        ): Boolean = action == Intent.ACTION_MY_PACKAGE_REPLACED &&
            settings.pushRelayEnabled &&
            settings.pushRelayMode == PushTransportMode.UNIFIED_PUSH &&
            settings.unifiedPushEndpoint.isNotBlank() &&
            existingInstanceToken == null
    }
}
