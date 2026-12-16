package com.soluce.openmailbox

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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.soluce.openmailbox.core.OutgoingAttachment
import com.soluce.openmailbox.data.ThemePreference
import com.soluce.openmailbox.feature.compose.ComposeInitialParams
import com.soluce.openmailbox.feature.compose.ComposeMode
import com.soluce.openmailbox.navigation.AppLaunchAction
import com.soluce.openmailbox.navigation.OpenMailboxNavGraph
import com.soluce.openmailbox.push.NotificationHelper
import com.soluce.openmailbox.security.AppLockOverlay
import com.soluce.openmailbox.theme.OpenMailboxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : FragmentActivity() {

    private val pendingAction = MutableStateFlow<AppLaunchAction?>(null)

    private val container get() = (application as OpenMailboxApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // OpenMailboxApp.onCreate() boots mailRepository asynchronously on Dispatchers.IO.
        intent?.let(::handleIncomingIntent)

        setContent {
            val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
            val action by pendingAction.collectAsStateWithLifecycle()
            val isLocked by container.appLockManager.isLocked.collectAsStateWithLifecycle()
            val isBooted by container.mailRepository.isBooted.collectAsStateWithLifecycle()

            val systemInDarkTheme = isSystemInDarkTheme()
            val darkTheme = when (settings.themePreference) {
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

            ReportDrawnWhen { isBooted }

            LaunchedEffect(settings.appLockEnabled) {
                if (settings.appLockEnabled) {
                    container.appLockManager.onAppForegrounded(
                        enabled = true,
                        timeoutSeconds = settings.appLockTimeoutSeconds,
                    )
                } else {
                    container.appLockManager.unlock()
                }
            }

            val shouldSecureWindow = settings.hideAppInRecents || (settings.appLockEnabled && isLocked)
            LaunchedEffect(shouldSecureWindow) {
                if (shouldSecureWindow) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            OpenMailboxTheme(
                themePreference = settings.themePreference,
                dynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                reduceMotion = settings.reduceMotion,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    OpenMailboxNavGraph(
                        mailRepository = container.mailRepository,
                        settingsRepository = container.settingsRepository,
                        pendingAction = action,
                        onActionConsumed = { pendingAction.value = null },
                    )
                    if (isLocked && settings.appLockEnabled) {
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
            (application as OpenMailboxApp).scheduleDeferredInit()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        val settings = container.settingsRepository.settings.value
        container.appLockManager.onAppForegrounded(
            enabled = settings.appLockEnabled,
            timeoutSeconds = settings.appLockTimeoutSeconds,
        )
        if (container.mailRepository.isBooted.value) {
            container.applicationScope.launch(Dispatchers.IO) {
                runCatching { container.mailRepository.onForeground() }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            container.appLockManager.onAppBackgrounded()
        }
        if (container.mailRepository.isBooted.value) {
            container.applicationScope.launch(Dispatchers.IO) {
                runCatching { container.mailRepository.onBackground() }
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent) {
        when (intent.action) {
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
        val name = resolveDisplayName(uri) ?: fallbackName
        val dir = File(cacheDir, "shared_intents").apply { mkdirs() }
        val target = File(dir, "${UUID.randomUUID()}_$name")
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
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }

    companion object {
        private val DefaultLightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DefaultDarkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

        private val OAUTH_SCHEMES = setOf(
            "openmailbox",
            "com.soluce.openmailbox",
            "com.googleusercontent.apps.894628345620-n02dmit6km3lipioghk4r6unjnmr5l98",
        )
    }
}
