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
import top.xihale.puremail.util.runSuspendCatching

/**
 * Restores the single configured background sync / push mode after device reboot or app update,
 * and reschedules `RTC_WAKEUP` digest alarms when the device timezone or system clock changes.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action ?: return
        if (!isSupportedAction(action)) {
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
                if (isTimeChangeAction(action)) {
                    if (settings.setupGuideCompleted) {
                        val hasDigestStreams =
                            if (settings.notificationsEnabled && !settings.notificationDigestEnabled) {
                                runSuspendCatching {
                                    container.mailRepository.hasScheduledDigestActivity()
                                }.getOrDefault(false)
                            } else {
                                false
                            }
                        container.syncScheduler.reconcileDigestSchedule(
                            settings = settings,
                            hasDigestStreams = hasDigestStreams,
                        )
                        runSuspendCatching {
                            container.reconcileScheduledSendAlarm()
                        }
                    }
                    return@launch
                }

                if (shouldMigrateLegacyRegistrationOnUpgrade(
                        action = action,
                        settings = settings,
                        existingInstanceToken = container.secretStore.getUnifiedPushInstanceToken(),
                    )
                ) {
                    val newToken = container.secretStore.getOrCreateUnifiedPushInstanceToken()
                    val pkg =
                        UnifiedPushReceiver.migrateLegacyRegistration(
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
                    runSuspendCatching {
                        container.reconcileScheduledSendAlarm()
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

        internal fun isTimeChangeAction(action: String?): Boolean = action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED

        internal fun isSupportedAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                isTimeChangeAction(action)

        internal fun shouldMigrateLegacyRegistrationOnUpgrade(
            action: String,
            settings: UserSettings,
            existingInstanceToken: String?,
        ): Boolean =
            action == Intent.ACTION_MY_PACKAGE_REPLACED &&
                settings.pushRelayEnabled &&
                settings.pushRelayMode == PushTransportMode.UNIFIED_PUSH &&
                settings.unifiedPushEndpoint.isNotBlank() &&
                existingInstanceToken == null
    }
}
