package top.xihale.puremail

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.navigation.AppLaunchAction
import top.xihale.puremail.navigation.PureMailNavHost
import top.xihale.puremail.navigation.PureMailWindowHost
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.system.PureMailShortcuts
import top.xihale.puremail.util.runSuspendCatching
import java.io.File
import java.util.UUID

class MainActivity : FragmentActivity() {

    private val pendingAction = MutableStateFlow<AppLaunchAction?>(null)

    private val app get() = application as PureMailApp
    private val container get() = app.container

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
            PureMailWindowHost(
                activity = this,
                container = container,
                reportDrawnWhenReady = true,
            ) {
                val isBooted by container.mailRepository.isBooted.collectAsStateWithLifecycle()
                val action by pendingAction.collectAsStateWithLifecycle()

                LaunchedEffect(isBooted) {
                    if (!isBooted) return@LaunchedEffect
                    // Let the first inbox frames settle before kicking off background IMAP sync.
                    delay(350L)
                    app.notifyMailForegroundIfStarted()
                }

                if (!isBooted) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface),
                    )
                    return@PureMailWindowHost
                }

                PureMailNavHost(
                    mailRepository = container.mailRepository,
                    settingsRepository = container.settingsRepository,
                    secretStore = container.secretStore,
                    pendingAction = action,
                    onActionConsumed = { pendingAction.value = null },
                    onSetupGuideCompleted = {
                        container.reconcileBackgroundSync(container.settingsRepository.settings.value)
                    },
                )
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
        private val OAUTH_SCHEMES = setOf(
            "puremail",
            "top.xihale.puremail",
            "com.googleusercontent.apps.894628345620-n02dmit6km3lipioghk4r6unjnmr5l98",
        )
    }
}

internal fun shouldSecureWindow(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    hideAppInRecents: Boolean,
): Boolean = !settingsLoaded || appLockEnabled || hideAppInRecents
