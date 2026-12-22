package top.xihale.puremail.navigation

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.security.AppLockOverlay
import top.xihale.puremail.shouldSecureWindow
import top.xihale.puremail.theme.PureMailTheme

/**
 * Shared in-process handoff state across [top.xihale.puremail.MainActivity] and [RouteActivity]
 * for payloads that cannot or should not be flattened into Intent extras.
 */
object RouteLaunchState {
    val pendingOAuthCallback = MutableStateFlow<String?>(null)
    val pendingReauthCallback = MutableStateFlow<Pair<String, String>?>(null)

    @Volatile
    var pendingReauthAccountId: String? = null

    @Volatile
    var pendingComposePrefill: ComposeInitialParams? = null

    @Volatile
    var pendingBurstBundle: InboxListItem.BurstBundle? = null
}

/**
 * Shared Compose window shell used by both [top.xihale.puremail.MainActivity] and [RouteActivity]
 * so theme, edge-to-edge bars, window background, `FLAG_SECURE`, reduced motion, and app lock
 * stay identical across every native cross-Activity transition.
 */
@Composable
internal fun PureMailWindowHost(
    activity: FragmentActivity,
    container: AppContainer,
    reportDrawnWhenReady: Boolean = true,
    content: @Composable () -> Unit,
) {
    val initialWindowSettings = remember {
        PureMailWindowSettings.from(container.settingsRepository.settings.value)
    }
    val windowSettingsFlow = remember {
        container.settingsRepository.settings
            .map(PureMailWindowSettings::from)
            .distinctUntilChanged()
    }
    val windowSettings by windowSettingsFlow.collectAsStateWithLifecycle(
        initialValue = initialWindowSettings,
    )
    val settingsLoaded by container.settingsRepository.isLoaded.collectAsStateWithLifecycle()
    val isLocked by container.appLockManager.isLocked.collectAsStateWithLifecycle()
    val isBooted by container.mailRepository.isBooted.collectAsStateWithLifecycle()

    var systemAnimatorsEnabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                systemAnimatorsEnabled = ValueAnimator.areAnimatorsEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemInDarkTheme = isSystemInDarkTheme()
    val darkTheme = when (windowSettings.themePreference) {
        ThemePreference.SYSTEM -> systemInDarkTheme
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    DisposableEffect(activity, darkTheme) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = Color.TRANSPARENT,
                darkScrim = Color.TRANSPARENT,
            ) { darkTheme },
            navigationBarStyle = SystemBarStyle.auto(
                lightScrim = DefaultLightScrim,
                darkScrim = DefaultDarkScrim,
            ) { darkTheme },
        )
        onDispose {}
    }

    if (reportDrawnWhenReady) {
        ReportDrawnWhen { isBooted && settingsLoaded }
    }

    LaunchedEffect(settingsLoaded, windowSettings.appLockEnabled) {
        if (!settingsLoaded) return@LaunchedEffect
        container.appLockManager.onAppForegrounded(
            enabled = windowSettings.appLockEnabled,
            timeoutSeconds = windowSettings.appLockTimeoutSeconds,
        )
    }

    val secureWindow = shouldSecureWindow(
        settingsLoaded = settingsLoaded,
        appLockEnabled = windowSettings.appLockEnabled,
        hideAppInRecents = windowSettings.hideAppInRecents,
    )
    LaunchedEffect(activity, secureWindow) {
        val currentSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (secureWindow != currentSecure) {
            if (secureWindow) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    PureMailTheme(
        themePreference = windowSettings.themePreference,
        dynamicColor = windowSettings.dynamicColor,
        pureDark = windowSettings.pureDark,
        reduceMotion = windowSettings.reduceMotion || !systemAnimatorsEnabled,
    ) {
        val surfaceColor = MaterialTheme.colorScheme.surface
        val surfaceArgb = surfaceColor.toArgb()
        DisposableEffect(activity, surfaceArgb) {
            val currentBg = activity.window.decorView.background as? ColorDrawable
            if (currentBg?.color != surfaceArgb) {
                activity.window.setBackgroundDrawable(ColorDrawable(surfaceArgb))
            }
            onDispose {}
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(surfaceColor),
        ) {
            if (settingsLoaded && !(isLocked && windowSettings.appLockEnabled)) {
                content()
            }
            if (settingsLoaded && isLocked && windowSettings.appLockEnabled) {
                AppLockOverlay(
                    activity = activity,
                    onUnlocked = { container.appLockManager.unlock() },
                )
            }
        }
    }
}

@Immutable
private data class PureMailWindowSettings(
    val themePreference: ThemePreference,
    val dynamicColor: Boolean,
    val pureDark: Boolean,
    val reduceMotion: Boolean,
    val appLockEnabled: Boolean,
    val appLockTimeoutSeconds: Int,
    val hideAppInRecents: Boolean,
) {
    companion object {
        fun from(settings: UserSettings): PureMailWindowSettings =
            PureMailWindowSettings(
                themePreference = settings.themePreference,
                dynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                reduceMotion = settings.reduceMotion,
                appLockEnabled = settings.appLockEnabled,
                appLockTimeoutSeconds = settings.appLockTimeoutSeconds,
                hideAppInRecents = settings.hideAppInRecents,
            )
    }
}

private val DefaultLightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DefaultDarkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
