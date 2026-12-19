package top.xihale.puremail.navigation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import top.xihale.puremail.MainActivity
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.shouldSecureWindow
import top.xihale.puremail.util.runSuspendCatching

/**
 * Secondary Activity hosting any pushed [Route] so every screen-to-screen back gesture
 * uses Android's genuine system WindowManager / SurfaceFlinger cross-Activity predictive back.
 */
class RouteActivity : FragmentActivity() {

    private val container get() = (application as PureMailApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val route = decodeRoute(intent) ?: run {
            finish()
            return
        }

        // Fail-closed window security before first frame until persisted settings confirm otherwise.
        val secure = shouldSecureWindow(
            settingsLoaded = container.settingsRepository.isLoaded.value,
            appLockEnabled = container.settingsRepository.settings.value.appLockEnabled,
            hideAppInRecents = container.settingsRepository.settings.value.hideAppInRecents,
        )
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        enableEdgeToEdge()

        if (!container.mailRepository.isBooted.value) {
            container.applicationScope.launch(Dispatchers.IO) {
                runSuspendCatching { container.mailRepository.boot(prefetchUi = true) }
            }
        }

        setContent {
            PureMailWindowHost(
                activity = this,
                container = container,
                reportDrawnWhenReady = false,
            ) {
                val isBooted by container.mailRepository.isBooted.collectAsStateWithLifecycle()
                if (!isBooted) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface),
                    )
                    return@PureMailWindowHost
                }
                PureMailRouteContent(
                    route = route,
                    mailRepository = container.mailRepository,
                    settingsRepository = container.settingsRepository,
                    secretStore = container.secretStore,
                    onNavigate = { nextRoute -> openRoute(nextRoute) },
                    onNavigateBack = { finish() },
                    onResetToRoot = { resetToMainRoot() },
                )
            }
        }
    }

    private fun openRoute(route: Route) {
        startActivity(createIntent(this, route))
        if (container.settingsRepository.settings.value.reduceMotion) {
            applyReducedTransition(open = true)
        }
    }

    private fun resetToMainRoot() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        if (container.settingsRepository.settings.value.reduceMotion) {
            applyReducedTransition(open = true)
        }
        finish()
    }

    override fun finish() {
        super.finish()
        if (container.settingsRepository.settings.value.reduceMotion) {
            applyReducedTransition(open = false)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyReducedTransition(open: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                if (open) OVERRIDE_TRANSITION_OPEN else OVERRIDE_TRANSITION_CLOSE,
                android.R.anim.fade_in,
                android.R.anim.fade_out,
            )
        } else {
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
    }

    companion object {
        private const val EXTRA_ROUTE_JSON = "top.xihale.puremail.EXTRA_ROUTE_JSON"
        private val routeJson = Json { ignoreUnknownKeys = true }

        fun createIntent(context: Context, route: Route): Intent =
            Intent(context, RouteActivity::class.java).apply {
                putExtra(EXTRA_ROUTE_JSON, routeJson.encodeToString(Route.serializer(), route))
            }

        private fun decodeRoute(intent: Intent?): Route? {
            val raw = intent?.getStringExtra(EXTRA_ROUTE_JSON) ?: return null
            return runCatching {
                routeJson.decodeFromString(Route.serializer(), raw)
            }.getOrNull()
        }
    }
}
