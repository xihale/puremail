package top.xihale.puremail.navigation

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.format.DateFormat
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toDrawable
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.BootState
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.attachment.AttachmentNavQueue
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.thread.ThreadNavQueue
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
    var pendingOAuthProviderName: String? = null

    @Volatile
    var pendingOAuthReturnToCaller: Boolean = false

    @Volatile
    var pendingReauthAccountId: String? = null

    @Volatile
    var pendingComposePrefill: ComposeInitialParams? = null

    val pendingUndoSendReopen = MutableStateFlow<ComposeInitialParams?>(null)
    val pendingMailboxScope = MutableStateFlow<ThreadScope?>(null)

    private val threadQueuesLock = Any()
    private val threadQueues =
        object : LinkedHashMap<String, ThreadNavQueue>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ThreadNavQueue>?): Boolean = size > MAX_CACHED_THREAD_QUEUES
        }
    private var threadQueueSequence: Long = 0L

    fun registerThreadQueue(queue: ThreadNavQueue): String =
        synchronized(threadQueuesLock) {
            val id = "q_${++threadQueueSequence}"
            threadQueues[id] = queue
            id
        }

    fun getThreadQueue(queueId: String?): ThreadNavQueue? {
        if (queueId == null) return null
        return synchronized(threadQueuesLock) { threadQueues[queueId] }
    }

    private val attachmentQueuesLock = Any()
    private val attachmentQueues =
        object : LinkedHashMap<String, AttachmentNavQueue>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AttachmentNavQueue>?): Boolean = size > MAX_CACHED_ATTACHMENT_QUEUES
        }
    private var attachmentQueueSequence: Long = 0L

    fun registerAttachmentQueue(queue: AttachmentNavQueue): String =
        synchronized(attachmentQueuesLock) {
            val id = "aq_${++attachmentQueueSequence}"
            attachmentQueues[id] = queue
            id
        }

    fun getAttachmentQueue(queueId: String?): AttachmentNavQueue? {
        if (queueId == null) return null
        return synchronized(attachmentQueuesLock) { attachmentQueues[queueId] }
    }

    private const val MAX_CACHED_THREAD_QUEUES = 8
    private const val MAX_CACHED_ATTACHMENT_QUEUES = 8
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
    val initialWindowSettings =
        remember {
            PureMailWindowSettings.from(container.settingsRepository.settings.value)
        }
    val windowSettingsFlow =
        remember {
            container.settingsRepository.settings
                .map(PureMailWindowSettings::from)
                .distinctUntilChanged()
        }
    val windowSettings by windowSettingsFlow.collectAsStateWithLifecycle(
        initialValue = initialWindowSettings,
    )
    val settingsLoaded by container.settingsRepository.isLoaded.collectAsStateWithLifecycle()
    val isLocked by container.appLockManager.isLocked.collectAsStateWithLifecycle()
    val hasUnlockedOnce by container.appLockManager.hasUnlockedOnce.collectAsStateWithLifecycle()
    val bootState by container.mailRepository.bootState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current

    var systemAnimatorsEnabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    var is24HourClock by remember(activity) { mutableStateOf(DateFormat.is24HourFormat(activity)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, activity) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    systemAnimatorsEnabled = ValueAnimator.areAnimatorsEnabled()
                    is24HourClock = DateFormat.is24HourFormat(activity)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemInDarkTheme = isSystemInDarkTheme()
    val darkTheme =
        when (windowSettings.themePreference) {
            ThemePreference.SYSTEM -> systemInDarkTheme
            ThemePreference.LIGHT -> false
            ThemePreference.DARK -> true
        }

    DisposableEffect(activity, darkTheme) {
        activity.enableEdgeToEdge(
            statusBarStyle =
                SystemBarStyle.auto(
                    lightScrim = Color.TRANSPARENT,
                    darkScrim = Color.TRANSPARENT,
                ) { darkTheme },
            navigationBarStyle =
                SystemBarStyle.auto(
                    lightScrim = DefaultLightScrim,
                    darkScrim = DefaultDarkScrim,
                ) { darkTheme },
        )
        onDispose {}
    }

    if (reportDrawnWhenReady) {
        ReportDrawnWhen {
            shouldReportDrawn(
                bootState = bootState,
                settingsLoaded = settingsLoaded,
            )
        }
    }

    LaunchedEffect(settingsLoaded, windowSettings.appLockEnabled) {
        if (!settingsLoaded) return@LaunchedEffect
        container.appLockManager.onAppForegrounded(
            enabled = windowSettings.appLockEnabled,
            timeoutSeconds = windowSettings.appLockTimeoutSeconds,
        )
    }

    val secureWindow =
        shouldSecureWindow(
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
        is24HourClock = is24HourClock,
    ) {
        val surfaceColor = MaterialTheme.colorScheme.surface
        val surfaceArgb = surfaceColor.toArgb()
        DisposableEffect(activity, surfaceArgb) {
            val currentBg = activity.window.decorView.background as? ColorDrawable
            if (currentBg?.color != surfaceArgb) {
                activity.window.setBackgroundDrawable(surfaceArgb.toDrawable())
            }
            onDispose {}
        }

        val mountContent =
            shouldMountProtectedContent(
                settingsLoaded = settingsLoaded,
                appLockEnabled = windowSettings.appLockEnabled,
                isLocked = isLocked,
                hasUnlockedOnce = hasUnlockedOnce,
            )
        val showLockOverlay =
            shouldShowAppLockOverlay(
                settingsLoaded = settingsLoaded,
                appLockEnabled = windowSettings.appLockEnabled,
                isLocked = isLocked,
            )

        LaunchedEffect(showLockOverlay) {
            if (showLockOverlay) {
                focusManager.clearFocus(force = true)
            }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(surfaceColor),
        ) {
            if (mountContent) {
                val contentModifier =
                    if (showLockOverlay) {
                        Modifier
                            .fillMaxSize()
                            .focusProperties {
                                canFocus = false
                                onEnter = { cancelFocusChange() }
                            }.clearAndSetSemantics {
                                hideFromAccessibility()
                            }.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial)
                                            .changes
                                            .forEach { it.consume() }
                                    }
                                }
                            }
                    } else {
                        Modifier.fillMaxSize()
                    }
                Box(modifier = contentModifier) {
                    content()
                }
            }
            if (showLockOverlay) {
                AppLockOverlay(
                    activity = activity,
                    canAuthenticateCheck = { container.appLockManager.canAuthenticate(activity) },
                    onUnlocked = { container.appLockManager.unlock() },
                    onDisableAppLock = {
                        container.applicationScope.launch {
                            container.settingsRepository.setAppLockEnabled(false)
                        }
                        container.appLockManager.unlock()
                    },
                    modifier = Modifier.zIndex(1f),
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

internal fun shouldMountProtectedContent(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    isLocked: Boolean,
    hasUnlockedOnce: Boolean,
): Boolean = settingsLoaded && (!appLockEnabled || !isLocked || hasUnlockedOnce)

internal fun shouldShowAppLockOverlay(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    isLocked: Boolean,
): Boolean = settingsLoaded && appLockEnabled && isLocked

internal fun shouldReportDrawn(
    bootState: BootState,
    settingsLoaded: Boolean,
): Boolean = settingsLoaded && bootState !is BootState.Loading

private val DefaultLightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DefaultDarkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
