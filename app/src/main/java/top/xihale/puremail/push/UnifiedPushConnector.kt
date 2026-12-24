package top.xihale.puremail.push

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Metadata for an installed UnifiedPush distributor app (e.g. ntfy, Sunup, NextPush).
 */
data class UnifiedPushDistributor(
    val packageName: String,
    val label: String,
)

/**
 * Pure-Android UnifiedPush connector (zero external SDKs).
 *
 * Uses standard UnifiedPush broadcast intents to discover installed distributors and
 * request/revoke an endpoint for PureMail.
 */
object UnifiedPushConnector {
    const val ACTION_REGISTER = "org.unifiedpush.android.distributor.REGISTER"
    const val ACTION_UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"

    const val EXTRA_APPLICATION = "application"
    const val EXTRA_TOKEN = "token"
    const val EXTRA_PI = "pi"

    const val DEFAULT_INSTANCE_TOKEN = "puremail-default"
    private const val PREFERRED_NTFY_PACKAGE = "io.heckel.ntfy"

    /**
     * Discovers installed UnifiedPush distributors on the device.
     * Prefers `io.heckel.ntfy` first if installed.
     */
    fun discoverDistributors(context: Context): List<UnifiedPushDistributor> {
        val pm = context.packageManager
        val intent = Intent(ACTION_REGISTER)
        val receivers =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryBroadcastReceivers(intent, 0)
            }

        return receivers
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
                UnifiedPushDistributor(packageName = pkg, label = label)
            }.distinctBy { it.packageName }
            .sortedWith(
                compareByDescending<UnifiedPushDistributor> { it.packageName == PREFERRED_NTFY_PACKAGE }
                    .thenBy { it.label.lowercase() },
            )
    }

    /**
     * Sends a UnifiedPush `REGISTER` broadcast to [distributorPackage] (or the first discovered
     * distributor if omitted). Returns the targeted package name, or `null` if none is installed.
     */
    fun register(
        context: Context,
        distributorPackage: String? = null,
    ): String? {
        val targetPkg =
            distributorPackage?.takeIf { it.isNotBlank() }
                ?: discoverDistributors(context).firstOrNull()?.packageName
                ?: return null

        val dummyPending =
            PendingIntent.getBroadcast(
                context.applicationContext,
                0,
                Intent("top.xihale.puremail.UNIFIEDPUSH_AUTH").setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE,
            )

        val registerIntent =
            Intent(ACTION_REGISTER).apply {
                setPackage(targetPkg)
                putExtra(EXTRA_APPLICATION, context.packageName)
                putExtra(EXTRA_TOKEN, DEFAULT_INSTANCE_TOKEN)
                putExtra(EXTRA_PI, dummyPending)
            }
        context.applicationContext.sendBroadcast(registerIntent)
        return targetPkg
    }

    /**
     * Sends a UnifiedPush `UNREGISTER` broadcast to [distributorPackage] (or all discovered
     * distributors if omitted).
     */
    fun unregister(
        context: Context,
        distributorPackage: String? = null,
    ) {
        val targets =
            if (!distributorPackage.isNullOrBlank()) {
                listOf(distributorPackage)
            } else {
                discoverDistributors(context).map { it.packageName }
            }
        for (pkg in targets) {
            val unregisterIntent =
                Intent(ACTION_UNREGISTER).apply {
                    setPackage(pkg)
                    putExtra(EXTRA_TOKEN, DEFAULT_INSTANCE_TOKEN)
                }
            context.applicationContext.sendBroadcast(unregisterIntent)
        }
    }
}
