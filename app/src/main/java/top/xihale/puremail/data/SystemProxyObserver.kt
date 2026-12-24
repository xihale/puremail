package top.xihale.puremail.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.ProxyInfo
import android.net.Uri
import android.util.Log
import top.xihale.puremail.core.NativeMailCoreGateway
import top.xihale.puremail.data.diagnostics.DiagnosticCategory
import top.xihale.puremail.data.diagnostics.DiagnosticLevel
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mirrors Android's system/VPN HTTP proxy (e.g. FlClash's 127.0.0.1:7890) into the Rust
 * mail core so IMAP and OAuth HTTP connections keep working even when a VPN's TUN TCP stack stalls.
 */
class SystemProxyObserver(
    context: Context,
    private val diagnosticLogStore: DiagnosticLogStore? = null,
) {
    private val appContext = context.applicationContext
    private val started = AtomicBoolean(false)

    @Volatile
    private var lastSignature: String? = null

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                syncCurrentProxy(linkProperties.httpProxy)
            }

            override fun onLost(network: Network) {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val fallbackNetwork = cm?.activeNetwork?.takeIf { it != network }
                syncCurrentProxy(fallbackNetwork?.let { cm.getLinkProperties(it)?.httpProxy })
            }
        }

    fun start() {
        val cm =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
        val activeProxy = cm.activeNetwork?.let { cm.getLinkProperties(it)?.httpProxy }
        if (!started.compareAndSet(false, true)) {
            syncCurrentProxy(activeProxy)
            return
        }
        syncCurrentProxy(activeProxy)
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.onFailure { err ->
            Log.w(TAG, "Failed to register network callback for HTTP proxy: ${err.message}")
            diagnosticLogStore?.record(
                category = DiagnosticCategory.NETWORK,
                level = DiagnosticLevel.WARN,
                message = "Failed to register network callback: ${err.message}",
            )
        }
    }

    private fun syncCurrentProxy(linkProxy: ProxyInfo?) {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val proxy = cm?.defaultProxy ?: linkProxy
        val host = proxy?.host?.trim()?.takeIf { it.isNotEmpty() }
        val port = proxy?.port ?: -1
        val isUsable =
            proxy != null &&
                host != null &&
                port in 1..65535 &&
                (proxy.pacFileUrl == null || proxy.pacFileUrl == Uri.EMPTY)

        val effectiveHost = if (isUsable) host else null
        val effectivePort = if (isUsable) port else 0
        val exclusions =
            if (isUsable) {
                proxy.exclusionList
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
            } else {
                emptyList()
            }
        val signature = "$effectiveHost:$effectivePort:${exclusions.joinToString(",")}"
        if (signature == lastSignature) return
        lastSignature = signature

        runCatching {
            NativeMailCoreGateway.setHttpProxy(effectiveHost, effectivePort, exclusions)
        }.onSuccess {
            if (effectiveHost != null) {
                Log.i(TAG, "System HTTP proxy updated: $effectiveHost:$effectivePort (${exclusions.size} exclusions)")
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.NETWORK,
                    level = DiagnosticLevel.DEBUG,
                    message = "System HTTP proxy updated (port=$effectivePort, exclusions=${exclusions.size})",
                )
            } else {
                Log.i(TAG, "System HTTP proxy cleared")
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.NETWORK,
                    level = DiagnosticLevel.DEBUG,
                    message = "System HTTP proxy cleared",
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to push HTTP proxy to native core: ${err.message}")
            diagnosticLogStore?.record(
                category = DiagnosticCategory.NETWORK,
                level = DiagnosticLevel.WARN,
                message = "Failed to push HTTP proxy to native core: ${err.message}",
            )
        }
    }

    private companion object {
        const val TAG = "SystemProxyObserver"
    }
}
