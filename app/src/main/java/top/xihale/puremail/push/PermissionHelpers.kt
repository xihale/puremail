package top.xihale.puremail.push

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import top.xihale.puremail.data.UserSettings

/**
 * Resolved background mail delivery mode matching [SyncScheduler.reconcile].
 */
enum class BackgroundDeliveryMode {
    /** Notifications disabled, or notifications on with manual refresh only. */
    OFF,

    /** Periodic WorkManager polling (benefits from ignoring battery optimization). */
    PERIODIC_POLL,

    /** IMAP IDLE foreground service (benefits from ignoring battery optimization). */
    INSTANT_PUSH,

    /** Active UnifiedPush / PushRelay endpoint (zero polling, no battery exemption needed). */
    UNIFIED_PUSH,
}

/**
 * Pure helper mapping [UserSettings] to the single active [BackgroundDeliveryMode].
 */
fun resolveBackgroundDeliveryMode(settings: UserSettings): BackgroundDeliveryMode {
    if (!settings.notificationsEnabled) return BackgroundDeliveryMode.OFF
    if (settings.pushRelayEnabled && settings.unifiedPushEndpoint.isNotBlank()) {
        return BackgroundDeliveryMode.UNIFIED_PUSH
    }
    if (settings.pushEnabled) return BackgroundDeliveryMode.INSTANT_PUSH
    if (settings.backgroundSyncEnabled) return BackgroundDeliveryMode.PERIODIC_POLL
    return BackgroundDeliveryMode.OFF
}

/**
 * Checks whether both runtime `POST_NOTIFICATIONS` (API 33+) and the system app notification
 * toggle are currently granted.
 */
fun isNotificationPermissionGranted(context: Context): Boolean {
    val runtimeGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    return runtimeGranted && NotificationManagerCompat.from(context).areNotificationsEnabled()
}

/**
 * Checks whether the app is currently exempted from Android Doze / battery optimization.
 */
fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return true
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * Opens system notification settings for PureMail.
 */
fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    runCatching { context.startActivity(intent) }
}

/**
 * Prompts the user to allow PureMail to ignore battery optimizations, falling back to the
 * general battery optimization settings list if the direct request intent is unavailable.
 */
@SuppressLint("BatteryLife")
fun requestIgnoreBatteryOptimizations(context: Context) {
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    val launched = runCatching {
        context.startActivity(directIntent)
        true
    }.getOrDefault(false)
    if (!launched) {
        val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { context.startActivity(fallbackIntent) }
    }
}
