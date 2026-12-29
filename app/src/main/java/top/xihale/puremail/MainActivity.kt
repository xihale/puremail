package top.xihale.puremail

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.BootState
import top.xihale.puremail.feature.compose.ComposeAttachmentStaging
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.compose.MAX_COMPOSE_ATTACHMENT_BYTES
import top.xihale.puremail.navigation.AppLaunchAction
import top.xihale.puremail.navigation.PureMailNavHost
import top.xihale.puremail.navigation.PureMailWindowHost
import top.xihale.puremail.push.NotificationHelper
import top.xihale.puremail.system.PureMailShortcuts
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetIntents
import java.io.File
import java.util.UUID

class MainActivity : FragmentActivity() {
    private val pendingAction = MutableStateFlow<AppLaunchAction?>(null)
    private var pendingExternalUriJob: Job? = null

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
        if (container.mailRepository.bootState.value is BootState.Loading) {
            triggerBoot()
        }
        if (savedInstanceState == null) {
            intent?.let(::handleIncomingIntent)
        }

        setContent {
            PureMailWindowHost(
                activity = this,
                container = container,
                reportDrawnWhenReady = true,
            ) {
                val bootState by container.mailRepository.bootState.collectAsStateWithLifecycle()
                val action by pendingAction.collectAsStateWithLifecycle()

                LaunchedEffect(bootState) {
                    if (bootState !is BootState.Ready) return@LaunchedEffect
                    // Let the first inbox frames settle before kicking off background IMAP sync.
                    delay(350L)
                    app.notifyMailForegroundIfStarted()
                }

                when (val state = bootState) {
                    BootState.Loading -> {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surface),
                        )
                    }

                    is BootState.Failed -> {
                        StartupBootErrorScreen(
                            errorMessage = state.message,
                            onRetry = ::triggerBoot,
                        )
                    }

                    BootState.Ready -> {
                        PureMailNavHost(
                            mailRepository = container.mailRepository,
                            settingsRepository = container.settingsRepository,
                            secretStore = container.secretStore,
                            diagnosticLogStore = container.diagnosticLogStore,
                            bulkAttachmentExporter = container.bulkAttachmentExporter,
                            pendingAction = action,
                            onActionConsumed = { pendingAction.value = null },
                            onSetupGuideCompleted = {
                                container.applicationScope.launch(Dispatchers.IO) {
                                    runSuspendCatching {
                                        container.reconcileBackgroundSync(container.settingsRepository.settings.value)
                                    }
                                }
                            },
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
    }

    private fun triggerBoot() {
        container.applicationScope.launch(Dispatchers.IO) {
            runSuspendCatching { container.mailRepository.boot(prefetchUi = true) }
        }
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
                PureMailShortcuts.reportShortcutUsed(this, PureMailShortcuts.STATIC_SHORTCUT_COMPOSE_ID)
                pendingAction.value =
                    AppLaunchAction.OpenCompose(
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                        ),
                    )
            }

            PureMailShortcuts.ACTION_SHORTCUT_SEARCH -> {
                PureMailShortcuts.reportShortcutUsed(this, PureMailShortcuts.STATIC_SHORTCUT_SEARCH_ID)
                pendingAction.value = AppLaunchAction.OpenSearch()
            }

            PureMailShortcuts.ACTION_SHORTCUT_INBOX -> {
                PureMailShortcuts.reportShortcutUsed(this, PureMailShortcuts.STATIC_SHORTCUT_INBOX_ID)
                pendingAction.value = AppLaunchAction.OpenInbox()
            }

            PureMailWidgetIntents.ACTION_OPEN_WIDGET_SCOPE -> {
                val accountId = intent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_ACCOUNT_ID)?.takeIf { it.isNotBlank() }
                val mailboxId = intent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_MAILBOX_ID)?.takeIf { it.isNotBlank() }
                pendingAction.value =
                    AppLaunchAction.OpenInbox(
                        mailboxId = mailboxId,
                        accountId = accountId,
                    )
            }

            PureMailWidgetIntents.ACTION_OPEN_WIDGET_COMPOSE -> {
                val accountId = intent.getStringExtra(PureMailWidgetIntents.EXTRA_WIDGET_ACCOUNT_ID)?.takeIf { it.isNotBlank() }
                pendingAction.value =
                    AppLaunchAction.OpenCompose(
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = accountId,
                        ),
                    )
            }

            NotificationHelper.ACTION_OPEN_OUTBOX -> {
                pendingAction.value = AppLaunchAction.OpenOutbox
            }

            NotificationHelper.ACTION_OPEN_DIGEST -> {
                val digestAction = parseDigestLaunchAction(intent) ?: return
                pendingAction.value = digestAction
            }

            NotificationHelper.ACTION_OPEN_THREAD -> {
                val threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID) ?: return
                val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID) ?: return
                val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID)?.takeIf { it.isNotBlank() }
                pendingAction.value = AppLaunchAction.OpenThread(threadId, mailboxId, emailId)
            }

            NotificationHelper.ACTION_REPLY_EMAIL -> {
                val emailId = intent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID) ?: return
                val threadId = intent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID)
                val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID)
                pendingAction.value =
                    AppLaunchAction.OpenCompose(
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
                        pendingAction.value =
                            AppLaunchAction.OpenCompose(
                                ComposeInitialParams(
                                    mode = ComposeMode.NEW,
                                    prefillTo = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList().orEmpty(),
                                    prefillCc = intent.getStringArrayExtra(Intent.EXTRA_CC)?.toList().orEmpty(),
                                    prefillBcc = intent.getStringArrayExtra(Intent.EXTRA_BCC)?.toList().orEmpty(),
                                    prefillSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty(),
                                    prefillBody = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                                    mailtoUri = uri.toString(),
                                ),
                            )
                    }

                    intent.type == "message/rfc822" || uri.path?.endsWith(".eml", ignoreCase = true) == true -> {
                        if (!IncomingIntentUriValidator.isAllowedUri(this, uri)) {
                            showEmlImportErrorToast(R.string.thread_error_read_eml)
                            return
                        }
                        launchAfterAppUnlock {
                            when (val result = withContext(Dispatchers.IO) { copyUriToTempFile(uri, "shared.eml") }) {
                                is TempFileCopyResult.Copied -> {
                                    pendingAction.value = AppLaunchAction.OpenMessageFile(result.path)
                                }

                                TempFileCopyResult.Oversized -> {
                                    showEmlImportErrorToast(R.string.thread_error_eml_too_large)
                                }

                                TempFileCopyResult.Unreadable -> {
                                    showEmlImportErrorToast(R.string.thread_error_read_eml)
                                }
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

    private fun handleShareIntent(
        intent: Intent,
        multiple: Boolean,
    ) {
        val to = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList().orEmpty()
        val cc = intent.getStringArrayExtra(Intent.EXTRA_CC)?.toList().orEmpty()
        val bcc = intent.getStringArrayExtra(Intent.EXTRA_BCC)?.toList().orEmpty()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val body = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()

        val uris: List<Uri> =
            if (multiple) {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else {
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            }

        launchAfterAppUnlock {
            val copyResults =
                withContext(Dispatchers.IO) {
                    uris.map(::copyUriToOutgoingAttachment)
                }
            val attachments = copyResults.filterIsInstance<SharedAttachmentCopyResult.Copied>().map { it.attachment }
            val oversizedFilenames = copyResults.filterIsInstance<SharedAttachmentCopyResult.Oversized>().map { it.filename }
            val unreadableFilenames = copyResults.filterIsInstance<SharedAttachmentCopyResult.Unreadable>().map { it.filename }
            pendingAction.value =
                AppLaunchAction.OpenCompose(
                    ComposeInitialParams(
                        mode = ComposeMode.NEW,
                        prefillTo = to,
                        prefillCc = cc,
                        prefillBcc = bcc,
                        prefillSubject = subject,
                        prefillBody = body,
                        sharedAttachments = attachments,
                        oversizedFilenames = oversizedFilenames,
                        unreadableFilenames = unreadableFilenames,
                    ),
                )
        }
    }

    private fun launchAfterAppUnlock(block: suspend () -> Unit) {
        pendingExternalUriJob?.cancel()
        pendingExternalUriJob =
            lifecycleScope.launch {
                awaitExternalIntentUnlocked()
                block()
            }
    }

    private suspend fun awaitExternalIntentUnlocked() {
        val settingsRepository = container.settingsRepository
        val appLockManager = container.appLockManager
        if (settingsRepository.isLoaded.value) {
            val settings = settingsRepository.settings.value
            appLockManager.onAppForegrounded(
                enabled = settings.appLockEnabled,
                timeoutSeconds = settings.appLockTimeoutSeconds,
            )
        }
        combine(
            settingsRepository.isLoaded,
            settingsRepository.settings,
            appLockManager.isLocked,
        ) { loaded, settings, locked ->
            !shouldDeferExternalIntentUriProcessing(
                settingsLoaded = loaded,
                appLockEnabled = settings.appLockEnabled,
                isLocked = locked,
            )
        }.first { it }
    }

    private fun showEmlImportErrorToast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_LONG).show()
    }

    private fun copyUriToOutgoingAttachment(uri: Uri): SharedAttachmentCopyResult {
        if (!IncomingIntentUriValidator.isAllowedUri(this, uri)) {
            return SharedAttachmentCopyResult.Unreadable(fallbackDisplayName(uri))
        }
        val mimeType = runCatching { contentResolver.getType(uri) }.getOrNull() ?: "application/octet-stream"
        val filename = resolveDisplayName(uri) ?: fallbackDisplayName(uri)
        return when (val result = copyUriToTempFile(uri, filename)) {
            is TempFileCopyResult.Copied -> {
                SharedAttachmentCopyResult.Copied(
                    OutgoingAttachment(
                        path = result.path,
                        filename = filename,
                        mimeType = mimeType,
                    ),
                )
            }

            TempFileCopyResult.Oversized -> {
                SharedAttachmentCopyResult.Oversized(filename)
            }

            TempFileCopyResult.Unreadable -> {
                SharedAttachmentCopyResult.Unreadable(filename)
            }
        }
    }

    private fun copyUriToTempFile(
        uri: Uri,
        fallbackName: String,
    ): TempFileCopyResult {
        if (!IncomingIntentUriValidator.isAllowedUri(this, uri)) return TempFileCopyResult.Unreadable
        val rawName = resolveDisplayName(uri) ?: fallbackName
        val safeName = File(rawName).name.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "shared_file"
        val dir = ComposeAttachmentStaging.sharedDir(this)
        val target = File(dir, "${UUID.randomUUID()}_$safeName")
        return when (
            IncomingIntentUriValidator.copyValidatedUriToTempFile(
                context = this,
                uri = uri,
                target = target,
                maxBytes = MAX_COMPOSE_ATTACHMENT_BYTES,
            )
        ) {
            is IncomingUriCopyResult.Copied -> TempFileCopyResult.Copied(target.absolutePath)
            IncomingUriCopyResult.Oversized -> TempFileCopyResult.Oversized
            IncomingUriCopyResult.Unreadable -> TempFileCopyResult.Unreadable
        }
    }

    private fun fallbackDisplayName(uri: Uri): String =
        uri.lastPathSegment
            ?.let { File(it).name }
            ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: "attachment"

    private sealed interface TempFileCopyResult {
        data class Copied(
            val path: String,
        ) : TempFileCopyResult

        data object Oversized : TempFileCopyResult

        data object Unreadable : TempFileCopyResult
    }

    private sealed interface SharedAttachmentCopyResult {
        data class Copied(
            val attachment: OutgoingAttachment,
        ) : SharedAttachmentCopyResult

        data class Oversized(
            val filename: String,
        ) : SharedAttachmentCopyResult

        data class Unreadable(
            val filename: String,
        ) : SharedAttachmentCopyResult
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (!IncomingIntentUriValidator.isAllowedUri(this, uri)) return null
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        cursor
                            .getString(idx)
                            ?.let { File(it).name }
                            ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    companion object {
        private val OAUTH_SCHEMES =
            setOf(
                "puremail",
                "top.xihale.puremail",
                "com.googleusercontent.apps.894628345620-n02dmit6km3lipioghk4r6unjnmr5l98",
            )

        internal fun parseDigestLaunchAction(intent: Intent): AppLaunchAction.OpenDigest? {
            if (intent.action != NotificationHelper.ACTION_OPEN_DIGEST) return null
            val accountId = intent.getStringExtra(NotificationHelper.EXTRA_ACCOUNT_ID).orEmpty().trim()
            val mailboxId = intent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID).orEmpty().trim()
            val streamKey = intent.getStringExtra(NotificationHelper.EXTRA_STREAM_KEY).orEmpty().trim()
            val streamLabel = intent.getStringExtra(NotificationHelper.EXTRA_STREAM_LABEL).orEmpty().trim()
            val threadIds =
                NotificationHelper.boundedThreadIds(
                    intent.getStringArrayListExtra(NotificationHelper.EXTRA_THREAD_IDS).orEmpty(),
                )
            if (accountId.isBlank() && mailboxId.isBlank() && threadIds.isEmpty()) return null
            val windowStart = intent.getDoubleExtra(NotificationHelper.EXTRA_WINDOW_START, 0.0)
            val windowEnd = intent.getDoubleExtra(NotificationHelper.EXTRA_WINDOW_END, windowStart)
            return AppLaunchAction.OpenDigest(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                streamLabel = streamLabel,
                threadIds = threadIds,
                windowStart = windowStart,
                windowEnd = windowEnd,
            )
        }
    }
}

internal fun shouldSecureWindow(
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    hideAppInRecents: Boolean,
): Boolean = !settingsLoaded || appLockEnabled || hideAppInRecents

@Composable
private fun StartupBootErrorScreen(
    errorMessage: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = OpenMailboxSpacing.xxl),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.size(72.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                Text(
                    text = stringResource(R.string.startup_boot_error_title),
                    style =
                        MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

                Text(
                    text =
                        errorMessage.ifBlank {
                            stringResource(R.string.startup_boot_error_fallback)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

                Button(
                    onClick = onRetry,
                    shape = CircleShape,
                    modifier = Modifier.height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier =
                            Modifier
                                .padding(end = OpenMailboxSpacing.sm)
                                .size(20.dp),
                    )
                    Text(text = stringResource(R.string.startup_boot_retry_action))
                }
            }
        }
    }
}
