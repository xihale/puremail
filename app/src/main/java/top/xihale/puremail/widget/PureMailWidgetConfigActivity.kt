package top.xihale.puremail.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.MainActivity
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.mailboxes.mailboxDisplayName
import top.xihale.puremail.feature.mailboxes.mailboxIconFor
import top.xihale.puremail.navigation.PureMailWindowHost
import top.xihale.puremail.shouldSecureWindow
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.iconRes
import top.xihale.puremail.util.runSuspendCatching
import java.time.Instant
import java.time.ZoneId

/**
 * Reconfigurable Android AppWidget setup activity for [PureMailInboxWidget].
 *
 * Hosted inside [PureMailWindowHost] so App Lock gates all account/folder enumeration and
 * `FLAG_SECURE` stays fail-closed until settings confirm otherwise.
 */
class PureMailWidgetConfigActivity : FragmentActivity() {
    private val app get() = application as PureMailApp
    private val container get() = app.container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always default to CANCELED so back navigation or dismissal never leaves an orphan widget.
        setResult(RESULT_CANCELED)

        applyWindowSecurityFlag(
            shouldSecureWindow(
                settingsLoaded = container.settingsRepository.isLoaded.value,
                appLockEnabled = container.settingsRepository.settings.value.appLockEnabled,
                hideAppInRecents = container.settingsRepository.settings.value.hideAppInRecents,
            ),
        )
        enableEdgeToEdge()

        val appWidgetId =
            intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        setContent {
            PureMailWindowHost(
                activity = this,
                container = container,
                reportDrawnWhenReady = false,
            ) {
                PureMailWidgetConfigScreen(
                    container = container,
                    appWidgetId = appWidgetId,
                    onCancel = {
                        setResult(RESULT_CANCELED)
                        finish()
                    },
                    onOpenPureMail = {
                        startActivity(
                            Intent(this, MainActivity::class.java).apply {
                                action = Intent.ACTION_MAIN
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            },
                        )
                        setResult(RESULT_CANCELED)
                        finish()
                    },
                    onSaved = {
                        val resultIntent =
                            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    },
                )
            }
        }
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
}

private sealed interface SelectedWidgetScope {
    data object Unified : SelectedWidgetScope

    data class Folder(
        val accountId: String,
        val mailboxId: String,
    ) : SelectedWidgetScope
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PureMailWidgetConfigScreen(
    container: AppContainer,
    appWidgetId: Int,
    onCancel: () -> Unit,
    onOpenPureMail: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()

    val accounts by container.mailRepository.accounts.collectAsStateWithLifecycle()
    val mailboxes by container.mailRepository.mailboxes.collectAsStateWithLifecycle()
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()

    var isInitializing by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var selectedScope by remember { mutableStateOf<SelectedWidgetScope>(SelectedWidgetScope.Unified) }
    var labelText by remember { mutableStateOf("") }
    var hasCustomLabel by remember { mutableStateOf(false) }
    var previewThreads by remember { mutableStateOf<List<WidgetThreadItem>>(emptyList()) }

    val unifiedDefaultLabel = stringResource(R.string.widget_config_all_inboxes_title)

    fun defaultLabelFor(scope: SelectedWidgetScope): String =
        when (scope) {
            SelectedWidgetScope.Unified -> {
                unifiedDefaultLabel
            }

            is SelectedWidgetScope.Folder -> {
                val account = accounts.firstOrNull { it.id == scope.accountId }
                val mailbox = mailboxes.firstOrNull { it.id == scope.mailboxId }
                if (account != null && mailbox != null) {
                    val folderName = mailboxDisplayName(mailbox, resources)
                    PureMailWidgetUpdater.formatDefaultScopeTitle(
                        account = account,
                        mailbox = mailbox,
                        mailboxName = folderName,
                        scopedTitleFormat = { acc, folder ->
                            resources.getString(R.string.widget_scoped_title_format, acc, folder)
                        },
                    )
                } else {
                    unifiedDefaultLabel
                }
            }
        }

    // Boot repository (if needed) and load any existing scope configuration for reconfiguration.
    LaunchedEffect(appWidgetId) {
        withContext(Dispatchers.IO) {
            if (!container.mailRepository.isBooted.value) {
                runSuspendCatching { container.mailRepository.boot(prefetchUi = false) }
            }
        }
        val existingConfig =
            withContext(Dispatchers.IO) {
                runSuspendCatching {
                    val manager = GlanceAppWidgetManager(context.applicationContext)
                    val glanceId = manager.getGlanceIdBy(appWidgetId)
                    val prefs = getAppWidgetState(context.applicationContext, PreferencesGlanceStateDefinition, glanceId)
                    PureMailWidgetUpdater.readScopeConfig(prefs)
                }.getOrNull()
            } ?: WidgetScopeConfig.Unified

        val currentAccounts = container.mailRepository.accounts.value
        val currentMailboxes = container.mailRepository.mailboxes.value
        val initialSelection =
            if (existingConfig.scopeType == WidgetScopeType.MAILBOX && !existingConfig.mailboxId.isNullOrBlank()) {
                val matchedMailbox = currentMailboxes.firstOrNull { it.id == existingConfig.mailboxId && it.selectable }
                val matchedAccount = matchedMailbox?.let { mb -> currentAccounts.firstOrNull { it.id == mb.accountId } }
                if (matchedMailbox != null && matchedAccount != null) {
                    SelectedWidgetScope.Folder(accountId = matchedAccount.id, mailboxId = matchedMailbox.id)
                } else {
                    SelectedWidgetScope.Unified
                }
            } else {
                SelectedWidgetScope.Unified
            }

        selectedScope = initialSelection
        val defaultTitle =
            when (initialSelection) {
                SelectedWidgetScope.Unified -> {
                    unifiedDefaultLabel
                }

                is SelectedWidgetScope.Folder -> {
                    val account = currentAccounts.first { it.id == initialSelection.accountId }
                    val mailbox = currentMailboxes.first { it.id == initialSelection.mailboxId }
                    PureMailWidgetUpdater.formatDefaultScopeTitle(
                        account = account,
                        mailbox = mailbox,
                        mailboxName = mailboxDisplayName(mailbox, resources),
                        scopedTitleFormat = { acc, folder ->
                            resources.getString(R.string.widget_scoped_title_format, acc, folder)
                        },
                    )
                }
            }
        if (existingConfig.customTitle.isNotBlank()) {
            labelText = existingConfig.customTitle
            hasCustomLabel = existingConfig.customTitle != defaultTitle
        } else {
            labelText = defaultTitle
            hasCustomLabel = false
        }
        isInitializing = false
    }

    // Load live preview threads whenever the selected scope changes.
    LaunchedEffect(isInitializing, selectedScope, accounts, mailboxes, settings.timeFormat) {
        if (isInitializing || accounts.isEmpty()) {
            previewThreads = emptyList()
            return@LaunchedEffect
        }
        val queryScope =
            when (val scope = selectedScope) {
                SelectedWidgetScope.Unified -> ThreadScope.Unified
                is SelectedWidgetScope.Folder -> ThreadScope.Mailbox(scope.mailboxId)
            }
        val is24Hour =
            when (settings.timeFormat) {
                TimeFormatPreference.H24 -> true
                TimeFormatPreference.H12 -> false
                TimeFormatPreference.SYSTEM -> DateFormat.is24HourFormat(context)
            }
        val locale = PureMailWidgetUpdater.resolveActiveLocale(context)
        val yesterdayLabel = resources.getString(R.string.widget_time_yesterday)
        val unknownSender = resources.getString(R.string.widget_unknown_sender)
        val noSubject = resources.getString(R.string.widget_no_subject)

        val threads =
            withContext(Dispatchers.IO) {
                runSuspendCatching {
                    container.mailRepository.listThreads(scope = queryScope, limit = 2).threads
                }.getOrDefault(emptyList())
            }
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        previewThreads =
            threads.take(2).map { thread ->
                PureMailWidgetUpdater.toWidgetThreadItem(
                    thread = thread,
                    unknownSender = unknownSender,
                    noSubject = noSubject,
                    yesterdayLabel = yesterdayLabel,
                    is24Hour = is24Hour,
                    nowInstant = now,
                    zoneId = zone,
                    locale = locale,
                )
            }
    }

    val mailboxesByAccount =
        remember(mailboxes) {
            mailboxes
                .filter { it.selectable }
                .groupBy { it.accountId }
                .mapValues { (_, list) -> sortMailboxesForConfig(list) }
        }

    val previewUnreadCount =
        remember(selectedScope, mailboxes) {
            when (val scope = selectedScope) {
                SelectedWidgetScope.Unified -> {
                    mailboxes
                        .asSequence()
                        .filter { it.role == MailboxRole.INBOX }
                        .sumOf { it.unreadCount.coerceAtLeast(0) }
                }

                is SelectedWidgetScope.Folder -> {
                    mailboxes
                        .firstOrNull { it.id == scope.mailboxId }
                        ?.unreadCount
                        ?.coerceAtLeast(0)
                        ?: 0
                }
            }
        }

    val resolvedDefaultLabel = defaultLabelFor(selectedScope)
    val previewTitle = labelText.trim().ifEmpty { resolvedDefaultLabel }

    fun selectScope(next: SelectedWidgetScope) {
        val previousDefault = defaultLabelFor(selectedScope)
        val nextDefault = defaultLabelFor(next)
        selectedScope = next
        if (!hasCustomLabel || labelText.trim().isEmpty() || labelText.trim() == previousDefault) {
            labelText = nextDefault
            hasCustomLabel = false
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.widget_config_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.widget_config_close),
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            if (isInitializing) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (accounts.isEmpty()) {
                NoAccountsWidgetConfigState(
                    onOpenPureMail = onOpenPureMail,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .imePadding(),
                    contentPadding =
                        PaddingValues(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            top = OpenMailboxSpacing.sm,
                            bottom = 112.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
                ) {
                    // 1. Live Widget Preview Card
                    item(key = "widget_preview") {
                        WidgetPreviewCard(
                            title = previewTitle,
                            unreadCount = previewUnreadCount,
                            threads = previewThreads,
                        )
                    }

                    // 2. All Inboxes Option Card
                    item(key = "all_inboxes") {
                        AllInboxesOptionCard(
                            selected = selectedScope is SelectedWidgetScope.Unified,
                            onClick = { selectScope(SelectedWidgetScope.Unified) },
                        )
                    }

                    // 3. ACCOUNTS & FOLDERS Section Heading
                    item(key = "accounts_heading") {
                        Text(
                            text = stringResource(R.string.widget_config_accounts_section),
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 4.dp)
                                    .semantics { heading() },
                        )
                    }

                    // 4. Per-Account Folder Cards
                    items(
                        items = accounts,
                        key = { "account_${it.id}" },
                    ) { account ->
                        val accountFolders = mailboxesByAccount[account.id].orEmpty()
                        AccountFoldersCard(
                            account = account,
                            folders = accountFolders,
                            selectedMailboxId = (selectedScope as? SelectedWidgetScope.Folder)?.mailboxId,
                            onSelectFolder = { mailbox ->
                                selectScope(
                                    SelectedWidgetScope.Folder(
                                        accountId = account.id,
                                        mailboxId = mailbox.id,
                                    ),
                                )
                            },
                        )
                    }

                    // 5. Compact Widget Label Input Card
                    item(key = "widget_label_card") {
                        WidgetLabelInputCard(
                            value = labelText,
                            placeholder = resolvedDefaultLabel,
                            onValueChange = { updated ->
                                labelText = updated
                                hasCustomLabel = updated.trim().isNotEmpty() && updated.trim() != resolvedDefaultLabel
                            },
                        )
                    }
                }

                // Bottom Sticky Save Action Area
                val surfaceColor = MaterialTheme.colorScheme.surface
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors =
                                        listOf(
                                            surfaceColor.copy(alpha = 0f),
                                            surfaceColor.copy(alpha = 0.96f),
                                            surfaceColor,
                                        ),
                                ),
                            ).navigationBarsPadding()
                            .imePadding()
                            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                ) {
                    Button(
                        onClick = {
                            if (isSaving) return@Button
                            isSaving = true
                            val trimmed = labelText.trim()
                            val customTitle = if (trimmed == resolvedDefaultLabel) "" else trimmed
                            val config =
                                when (val scope = selectedScope) {
                                    SelectedWidgetScope.Unified -> {
                                        WidgetScopeConfig(
                                            scopeType = WidgetScopeType.UNIFIED,
                                            customTitle = customTitle,
                                        )
                                    }

                                    is SelectedWidgetScope.Folder -> {
                                        WidgetScopeConfig(
                                            scopeType = WidgetScopeType.MAILBOX,
                                            accountId = scope.accountId,
                                            mailboxId = scope.mailboxId,
                                            customTitle = customTitle,
                                        )
                                    }
                                }
                            coroutineScope.launch {
                                withContext(Dispatchers.IO) {
                                    runSuspendCatching {
                                        val manager = GlanceAppWidgetManager(context.applicationContext)
                                        val glanceId = manager.getGlanceIdBy(appWidgetId)
                                        PureMailWidgetUpdater.saveScopeAndRefreshWidget(
                                            context = context.applicationContext,
                                            glanceId = glanceId,
                                            appWidgetId = appWidgetId,
                                            scopeConfig = config,
                                        )
                                    }
                                }
                                isSaving = false
                                onSaved()
                            }
                        },
                        enabled = !isSaving,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.widget_config_save),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPreviewCard(
    title: String,
    unreadCount: Int,
    threads: List<WidgetThreadItem>,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shadowElevation = 2.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.md),
        ) {
            Column(
                modifier = Modifier.padding(OpenMailboxSpacing.md),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (unreadCount > 0) {
                            Box(
                                modifier =
                                    Modifier
                                        .heightIn(min = 22.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = unreadCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (threads.isEmpty()) {
                    Text(
                        text = stringResource(R.string.widget_empty_title),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        threads.forEach { thread ->
                            PreviewThreadRow(thread = thread)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewThreadRow(thread: WidgetThreadItem) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (thread.isUnread) MaterialTheme.colorScheme.primary else Color.Transparent,
                        ),
            )
            val senderColor =
                if (thread.isUnread) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            val subjectColor =
                if (thread.isUnread) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            Text(
                text =
                    buildAnnotatedString {
                        withStyle(
                            SpanStyle(
                                fontWeight = if (thread.isUnread) FontWeight.SemiBold else FontWeight.Medium,
                                color = senderColor,
                            ),
                        ) {
                            append(thread.sender)
                        }
                        withStyle(SpanStyle(color = subjectColor)) {
                            append(" · ")
                            append(thread.subject)
                        }
                    },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (thread.timestampLabel.isNotEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = thread.timestampLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AllInboxesOptionCard(
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 1.dp,
        border =
            if (selected) {
                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = mailboxIconFor(MailboxRole.INBOX),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.widget_config_all_inboxes_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.widget_config_all_inboxes_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            SelectionIndicator(selected = selected)
        }
    }
}

@Composable
private fun AccountFoldersCard(
    account: Account,
    folders: List<Mailbox>,
    selectedMailboxId: String?,
    onSelectFolder: (Mailbox) -> Unit,
) {
    val provider = remember(account) { inferEmailProvider(account) }
    val accountTitle = account.displayName.trim().ifEmpty { account.email.trim() }
    val showEmailSubtitle = account.email.isNotBlank() && !accountTitle.equals(account.email.trim(), ignoreCase = true)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.md),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(provider.iconRes()),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = accountTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showEmailSubtitle) {
                        Text(
                            text = account.email.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                folders.forEach { mailbox ->
                    val isSelected = selectedMailboxId == mailbox.id
                    val indentDp = (mailbox.depth.coerceIn(0, 2) * 14).dp
                    val rowBg =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                        } else {
                            Color.Transparent
                        }
                    val iconTint =
                        when {
                            isSelected -> MaterialTheme.colorScheme.primary
                            mailbox.role == MailboxRole.FLAGGED -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    val textColor =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = indentDp)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(rowBg)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { onSelectFolder(mailbox) },
                                ).padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = mailboxIconFor(mailbox.role),
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = mailboxDisplayName(mailbox),
                                style =
                                    if (isSelected) {
                                        MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                    } else {
                                        MaterialTheme.typography.bodyMedium
                                    },
                                color = textColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        SelectionIndicator(selected = isSelected)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionIndicator(selected: Boolean) {
    if (selected) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
    } else {
        Box(
            modifier =
                Modifier
                    .size(20.dp)
                    .border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = CircleShape,
                    ),
        )
    }
}

@Composable
private fun WidgetLabelInputCard(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.md),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.widget_config_label_field),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                placeholder = {
                    Text(
                        text = placeholder,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                shape = RoundedCornerShape(10.dp),
                colors =
                    TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NoAccountsWidgetConfigState(
    onOpenPureMail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(OpenMailboxSpacing.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.widget_config_no_accounts_title),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.widget_config_no_accounts_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = onOpenPureMail,
            shape = CircleShape,
        ) {
            Text(text = stringResource(R.string.widget_config_open_puremail))
        }
    }
}

internal fun inferEmailProvider(account: Account): EmailProvider {
    when (account.authentication) {
        Authentication.GOOGLE -> return EmailProvider.GOOGLE
        Authentication.MICROSOFT -> return EmailProvider.MICROSOFT
        else -> Unit
    }
    val host = account.imap.host.lowercase()
    val domain = account.email.substringAfter('@', "").lowercase()
    return when {
        host.contains("gmail") || host.contains("googlemail") || domain == "gmail.com" || domain == "googlemail.com" -> {
            EmailProvider.GOOGLE
        }

        host.contains("office365") || host.contains("outlook") || host.contains("hotmail") ||
            domain in setOf("outlook.com", "hotmail.com", "live.com", "msn.com") -> {
            EmailProvider.MICROSOFT
        }

        host.contains("qq.com") || domain == "qq.com" || domain == "foxmail.com" -> {
            EmailProvider.QQ_MAIL
        }

        host.contains("163.com") || host.contains("126.com") || domain in setOf("163.com", "126.com", "yeah.net") -> {
            EmailProvider.NETEASE_163
        }

        host.contains("fastmail") || domain.startsWith("fastmail.") -> {
            EmailProvider.FASTMAIL
        }

        host.contains("icloud") || host.contains("me.com") || domain in setOf("icloud.com", "me.com", "mac.com") -> {
            EmailProvider.ICLOUD
        }

        else -> {
            EmailProvider.CUSTOM
        }
    }
}

internal fun sortMailboxesForConfig(mailboxes: List<Mailbox>): List<Mailbox> {
    val rolePriority =
        mapOf(
            MailboxRole.INBOX to 0,
            MailboxRole.FLAGGED to 1,
            MailboxRole.ARCHIVE to 2,
            MailboxRole.SENT to 3,
            MailboxRole.DRAFTS to 4,
            MailboxRole.ALL to 5,
            MailboxRole.JUNK to 6,
            MailboxRole.TRASH to 7,
        )
    val system =
        mailboxes
            .filter { it.role != null }
            .sortedWith(
                compareBy<Mailbox>(
                    { rolePriority[it.role] ?: 100 },
                    { it.depth },
                    { it.name.lowercase() },
                ),
            )
    val custom =
        mailboxes
            .filter { it.role == null }
            .sortedWith(compareBy<Mailbox>({ it.depth }, { it.name.lowercase() }))
    return system + custom
}
