package top.xihale.puremail

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.navigation.AppLaunchAction
import top.xihale.puremail.navigation.PureMailNavGraph
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.security.AppLockOverlay
import top.xihale.puremail.system.PureMailShortcuts
import top.xihale.puremail.theme.PureMailTheme
import top.xihale.puremail.util.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : FragmentActivity() {

    private val pendingAction = MutableStateFlow<AppLaunchAction?>(null)
    private var isForegrounded = false

    private val container get() = (application as PureMailApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setOnExitAnimationListener { splashScreenView ->
            splashScreenView.remove()
        }
        super.onCreate(savedInstanceState)
        // Fail-closed window security before first frame until persisted settings confirm otherwise.
        applyWindowSecurityFlag(
            shouldSecureWindow(
                settingsLoaded = container.settingsRepository.isLoaded.value,
                appLockEnabled = container.settingsRepository.settings.value.appLockEnabled,
                hideAppInRecents = container.settingsRepository.settings.value.hideAppInRecents,
            ),
        )
        enableEdgeToEdge()

        // Boot native mail core with UI prefetch off the Main thread immediately.
        container.applicationScope.launch(Dispatchers.IO) {
            runSuspendCatching { container.mailRepository.boot(prefetchUi = true) }
        }
        intent?.let(::handleIncomingIntent)

        setContent {
            val initialWindowSettings = remember {
                MainActivityWindowSettings.from(container.settingsRepository.settings.value)
            }
            val windowSettingsFlow = remember {
                container.settingsRepository.settings
                    .map(MainActivityWindowSettings::from)
                    .distinctUntilChanged()
            }
            val windowSettings by windowSettingsFlow.collectAsStateWithLifecycle(
                initialValue = initialWindowSettings,
            )
            val settingsLoaded by container.settingsRepository.isLoaded.collectAsStateWithLifecycle()
            val action by pendingAction.collectAsStateWithLifecycle()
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

            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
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

            ReportDrawnWhen { isBooted && settingsLoaded }

            LaunchedEffect(isBooted) {
                if (!isBooted) return@LaunchedEffect
                // Let the first inbox frames settle before kicking off background IMAP sync.
                delay(350L)
                dispatchForegroundIfStarted()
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
            LaunchedEffect(secureWindow) {
                applyWindowSecurityFlag(secureWindow)
            }

            PureMailTheme(
                themePreference = windowSettings.themePreference,
                dynamicColor = windowSettings.dynamicColor,
                pureDark = windowSettings.pureDark,
                reduceMotion = windowSettings.reduceMotion || !systemAnimatorsEnabled,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    if (settingsLoaded && !(isLocked && windowSettings.appLockEnabled)) {
                        PureMailNavGraph(
                            mailRepository = container.mailRepository,
                            settingsRepository = container.settingsRepository,
                            pendingAction = action,
                            onActionConsumed = { pendingAction.value = null },
                            secretStore = container.secretStore,
                        )
                    }
                    if (settingsLoaded && isLocked && windowSettings.appLockEnabled) {
                        AppLockOverlay(
                            activity = this@MainActivity,
                            onUnlocked = { container.appLockManager.unlock() },
                        )
                    }
                }
            }
        }

        // Trigger non-critical background init (notification channels, WorkManager, PushService)
        // after the first frame is posted.
        window.decorView.post {
            (application as PureMailApp).scheduleDeferredInit()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        val settingsLoaded = container.settingsRepository.isLoaded.value
        val settings = container.settingsRepository.settings.value
        applyWindowSecurityFlag(
            shouldSecureWindow(
                settingsLoaded = settingsLoaded,
                appLockEnabled = settings.appLockEnabled,
                hideAppInRecents = settings.hideAppInRecents,
            ),
        )
        if (settingsLoaded) {
            container.appLockManager.onAppForegrounded(
                enabled = settings.appLockEnabled,
                timeoutSeconds = settings.appLockTimeoutSeconds,
            )
        }
        if (container.mailRepository.isBooted.value) {
            dispatchForegroundIfStarted()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            isForegrounded = false
            val settings = container.settingsRepository.settings.value
            if (settings.appLockEnabled && settings.appLockTimeoutSeconds <= 0) {
                container.appLockManager.lockNow()
            } else {
                container.appLockManager.onAppBackgrounded()
            }
            container.secretStore.clearCache()
            container.mailRepository.onBackground()
        }
    }

    private fun dispatchForegroundIfStarted() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!container.mailRepository.isBooted.value || isForegrounded) return
        isForegrounded = true
        container.mailRepository.onForeground()
    }

    private fun applyWindowSecurityFlag(secure: Boolean) {
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun handleIncomingIntent(intent: Intent) {
        when (intent.action) {
            PureMailShortcuts.ACTION_SHORTCUT_COMPOSE -> {
                val accountId = intent.getStringExtra(PureMailShortcuts.EXTRA_ACCOUNT_ID)
                    ?.takeIf { it.isNotBlank() }
                val shortcutId = if (accountId != null) {
                    PureMailShortcuts.dynamicShortcutIdForAccount(accountId)
                } else {
                    PureMailShortcuts.STATIC_SHORTCUT_COMPOSE_ID
                }
                PureMailShortcuts.reportShortcutUsed(this, shortcutId)
                pendingAction.value = AppLaunchAction.OpenCompose(
                    ComposeInitialParams(
                        mode = ComposeMode.NEW,
                        accountId = accountId,
                    ),
                )
            }
            PureMailShortcuts.ACTION_SHORTCUT_SEARCH -> {
                PureMailShortcuts.reportShortcutUsed(this, PureMailShortcuts.STATIC_SHORTCUT_SEARCH_ID)
                pendingAction.value = AppLaunchAction.OpenSearch()
            }
            PureMailShortcuts.ACTION_SHORTCUT_INBOX -> {
                PureMailShortcuts.reportShortcutUsed(this, PureMailShortcuts.STATIC_SHORTCUT_INBOX_ID)
                pendingAction.value = AppLaunchAction.OpenInbox
            }
            NotificationHelper.ACTION_OPEN_THREAD -> {
                val threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID) ?: return
                val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID) ?: return
                pendingAction.value = AppLaunchAction.OpenThread(threadId, mailboxId)
            }
            NotificationHelper.ACTION_REPLY_EMAIL -> {
                val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID) ?: return
                val threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID)
                val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID)
                pendingAction.value = AppLaunchAction.OpenCompose(
                    ComposeInitialParams(
                        mode = ComposeMode.REPLY,
                        replyToEmailId = emailId,
                        threadId = threadId,
                        mailboxId = mailboxId,
                    ),
                )
            }
            Intent.ACTION_VIEW, Intent.ACTION_SENDTO -> {
                val uri = intent.data ?: return
                val scheme = uri.scheme?.lowercase()
                when {
                    scheme in OAUTH_SCHEMES -> {
                        pendingAction.value = AppLaunchAction.OAuthCallback(uri.toString())
                    }
                    scheme == "mailto" -> {
                        pendingAction.value = AppLaunchAction.OpenCompose(
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                mailtoUri = uri.toString(),
                            ),
                        )
                    }
                    intent.type == "message/rfc822" || uri.path?.endsWith(".eml", ignoreCase = true) == true -> {
                        lifecycleScope.launch {
                            val localPath = withContext(Dispatchers.IO) { copyUriToTempFile(uri, "shared.eml") }
                            if (localPath != null) {
                                pendingAction.value = AppLaunchAction.OpenMessageFile(localPath)
                            }
                        }
                    }
                }
            }
            Intent.ACTION_SEND -> {
                handleShareIntent(intent, multiple = false)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                handleShareIntent(intent, multiple = true)
            }
        }
    }

    private fun handleShareIntent(intent: Intent, multiple: Boolean) {
        val to = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList().orEmpty()
        val cc = intent.getStringArrayExtra(Intent.EXTRA_CC)?.toList().orEmpty()
        val bcc = intent.getStringArrayExtra(Intent.EXTRA_BCC)?.toList().orEmpty()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val body = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()

        val uris: List<Uri> = if (multiple) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            }
        } else {
            val single = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            listOfNotNull(single)
        }

        lifecycleScope.launch {
            val attachments = withContext(Dispatchers.IO) {
                uris.mapNotNull(::copyUriToOutgoingAttachment)
            }
            pendingAction.value = AppLaunchAction.OpenCompose(
                ComposeInitialParams(
                    mode = ComposeMode.NEW,
                    prefillTo = to,
                    prefillCc = cc,
                    prefillBcc = bcc,
                    prefillSubject = subject,
                    prefillBody = body,
                    sharedAttachments = attachments,
                ),
            )
        }
    }

    private fun copyUriToOutgoingAttachment(uri: Uri): OutgoingAttachment? {
        val mimeType = contentResolver.getType(uri) ?: "application/octet-stream"
        val filename = resolveDisplayName(uri) ?: "attachment"
        val path = copyUriToTempFile(uri, filename) ?: return null
        return OutgoingAttachment(path = path, filename = filename, mimeType = mimeType)
    }

    private fun copyUriToTempFile(uri: Uri, fallbackName: String): String? {
        val rawName = resolveDisplayName(uri) ?: fallbackName
        val safeName = File(rawName).name.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "shared_file"
        val dir = File(cacheDir, "shared_intents").apply { mkdirs() }
        val target = File(dir, "${UUID.randomUUID()}_$safeName")
        return runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target.absolutePath
        }.getOrNull()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    cursor.getString(idx)
                        ?.let { File(it).name }
                        ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
                } else {
                    null
                }
            } else {
                null
            }
        }
    }

    companion object {
        private val DefaultLightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DefaultDarkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

        private val OAUTH_SCHEMES = setOf(
            "puremail",
            "top.xihale.puremail",
            "com.googleusercontent.apps.894628345620-n02dmit6km3lipioghk4r6unjnmr5l98",
        )
    }
}

@Immutable
private data class MainActivityWindowSettings(
    val themePreference: ThemePreference,
    val dynamicColor: Boolean,
    val pureDark: Boolean,
    val reduceMotion: Boolean,
    val appLockEnabled: Boolean,
    val appLockTimeoutSeconds: Int,
    val hideAppInRecents: Boolean,
) {
    companion object {
        fun from(settings: top.xihale.puremail.data.UserSettings): MainActivityWindowSettings =
            MainActivityWindowSettings(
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

internal fun shouldSecureWindow(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    hideAppInRecents: Boolean,
): Boolean = !settingsLoaded || appLockEnabled || hideAppInRecents
