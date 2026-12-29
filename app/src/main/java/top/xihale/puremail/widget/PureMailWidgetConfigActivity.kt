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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
import top.xihale.puremail.ui.components.StationeryIconButton
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.iconRes
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsOnTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.components.thingsTodayYellowContainerColor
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

internal sealed interface SelectedWidgetScope {
    data object Unified : SelectedWidgetScope

    data class Folder(
        val accountId: String,
        val mailboxId: String,
    ) : SelectedWidgetScope
}

internal data class InitialWidgetConfigState(
    val scope: SelectedWidgetScope,
    val labelText: String,
    val hasCustomLabel: Boolean,
    val folderWasRemoved: Boolean,
)

internal fun resolveInitialWidgetConfigState(
    existingConfig: WidgetScopeConfig,
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    unifiedDefaultLabel: String,
    mailboxDisplayNameResolver: (Mailbox) -> String,
    scopedTitleFormat: (accountLabel: String, folderLabel: String) -> String,
): InitialWidgetConfigState {
    if (existingConfig.scopeType == WidgetScopeType.MAILBOX) {
        val matchedMailbox =
            existingConfig.mailboxId
                ?.takeIf { it.isNotBlank() }
                ?.let { targetId -> mailboxes.firstOrNull { it.id == targetId && it.selectable } }
        val matchedAccount =
            matchedMailbox?.let { mb -> accounts.firstOrNull { it.id == mb.accountId } }
        if (matchedMailbox != null && matchedAccount != null) {
            val defaultTitle =
                PureMailWidgetUpdater.formatDefaultScopeTitle(
                    account = matchedAccount,
                    mailbox = matchedMailbox,
                    mailboxName = mailboxDisplayNameResolver(matchedMailbox),
                    scopedTitleFormat = scopedTitleFormat,
                )
            val existingTitle = existingConfig.customTitle.trim()
            return if (existingTitle.isNotEmpty()) {
                InitialWidgetConfigState(
                    scope = SelectedWidgetScope.Folder(accountId = matchedAccount.id, mailboxId = matchedMailbox.id),
                    labelText = existingTitle,
                    hasCustomLabel = existingTitle != defaultTitle,
                    folderWasRemoved = false,
                )
            } else {
                InitialWidgetConfigState(
                    scope = SelectedWidgetScope.Folder(accountId = matchedAccount.id, mailboxId = matchedMailbox.id),
                    labelText = defaultTitle,
                    hasCustomLabel = false,
                    folderWasRemoved = false,
                )
            }
        }
        return InitialWidgetConfigState(
            scope = SelectedWidgetScope.Unified,
            labelText = unifiedDefaultLabel,
            hasCustomLabel = false,
            folderWasRemoved = true,
        )
    }

    val existingTitle = existingConfig.customTitle.trim()
    return if (existingTitle.isNotEmpty()) {
        InitialWidgetConfigState(
            scope = SelectedWidgetScope.Unified,
            labelText = existingTitle,
            hasCustomLabel = existingTitle != unifiedDefaultLabel,
            folderWasRemoved = false,
        )
    } else {
        InitialWidgetConfigState(
            scope = SelectedWidgetScope.Unified,
            labelText = unifiedDefaultLabel,
            hasCustomLabel = false,
            folderWasRemoved = false,
        )
    }
}

internal suspend fun executeWidgetConfigSave(
    persist: suspend () -> Unit,
    onSuccess: () -> Unit,
    onFailure: (Throwable) -> Unit,
): Boolean {
    val result = runSuspendCatching { persist() }
    return if (result.isSuccess) {
        onSuccess()
        true
    } else {
        onFailure(result.exceptionOrNull() ?: IllegalStateException("Widget save failed"))
        false
    }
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

    var hasInitialized by rememberSaveable(appWidgetId) { mutableStateOf(false) }
    var selectedScopeTypeName by rememberSaveable(appWidgetId) { mutableStateOf(WidgetScopeType.UNIFIED.name) }
    var selectedAccountId by rememberSaveable(appWidgetId) { mutableStateOf<String?>(null) }
    var selectedMailboxId by rememberSaveable(appWidgetId) { mutableStateOf<String?>(null) }
    var labelText by rememberSaveable(appWidgetId) { mutableStateOf("") }
    var hasCustomLabel by rememberSaveable(appWidgetId) { mutableStateOf(false) }
    var showDeletedFolderNotice by rememberSaveable(appWidgetId) { mutableStateOf(false) }
    var hasSaveError by rememberSaveable(appWidgetId) { mutableStateOf(false) }

    var isInitializing by remember(appWidgetId) {
        mutableStateOf(!hasInitialized || !container.mailRepository.isBooted.value)
    }
    var isSaving by remember { mutableStateOf(false) }
    var isLoadingPreview by remember { mutableStateOf(false) }
    var previewThreads by remember { mutableStateOf<List<WidgetThreadItem>>(emptyList()) }

    val selectedScope: SelectedWidgetScope =
        if (selectedScopeTypeName == WidgetScopeType.MAILBOX.name &&
            !selectedAccountId.isNullOrBlank() &&
            !selectedMailboxId.isNullOrBlank()
        ) {
            SelectedWidgetScope.Folder(
                accountId = selectedAccountId!!,
                mailboxId = selectedMailboxId!!,
            )
        } else {
            SelectedWidgetScope.Unified
        }

    fun updateSelectedScope(scope: SelectedWidgetScope) {
        when (scope) {
            SelectedWidgetScope.Unified -> {
                selectedScopeTypeName = WidgetScopeType.UNIFIED.name
                selectedAccountId = null
                selectedMailboxId = null
            }

            is SelectedWidgetScope.Folder -> {
                selectedScopeTypeName = WidgetScopeType.MAILBOX.name
                selectedAccountId = scope.accountId
                selectedMailboxId = scope.mailboxId
            }
        }
    }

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

    // Boot repository (if needed) and hydrate persisted configuration only on first initialization.
    LaunchedEffect(appWidgetId) {
        if (!container.mailRepository.isBooted.value) {
            withContext(Dispatchers.IO) {
                runSuspendCatching { container.mailRepository.boot(prefetchUi = false) }
            }
        }
        if (hasInitialized) {
            isInitializing = false
            return@LaunchedEffect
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
        val initialState =
            resolveInitialWidgetConfigState(
                existingConfig = existingConfig,
                accounts = currentAccounts,
                mailboxes = currentMailboxes,
                unifiedDefaultLabel = unifiedDefaultLabel,
                mailboxDisplayNameResolver = { mailbox -> mailboxDisplayName(mailbox, resources) },
                scopedTitleFormat = { acc, folder ->
                    resources.getString(R.string.widget_scoped_title_format, acc, folder)
                },
            )
        updateSelectedScope(initialState.scope)
        labelText = initialState.labelText
        hasCustomLabel = initialState.hasCustomLabel
        showDeletedFolderNotice = initialState.folderWasRemoved
        hasInitialized = true
        isInitializing = false
    }

    // Load live preview threads whenever the selected scope changes, clearing stale threads immediately.
    LaunchedEffect(isInitializing, selectedScope, accounts, mailboxes, settings.timeFormat) {
        if (isInitializing || accounts.isEmpty()) {
            previewThreads = emptyList()
            isLoadingPreview = false
            return@LaunchedEffect
        }
        previewThreads = emptyList()
        isLoadingPreview = true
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
        isLoadingPreview = false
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

    val isPreviewInboxScope =
        remember(selectedScope, mailboxes) {
            when (val scope = selectedScope) {
                SelectedWidgetScope.Unified -> {
                    true
                }

                is SelectedWidgetScope.Folder -> {
                    mailboxes.firstOrNull { it.id == scope.mailboxId }?.role == MailboxRole.INBOX
                }
            }
        }

    val resolvedDefaultLabel = defaultLabelFor(selectedScope)
    val previewTitle = labelText.trim().ifEmpty { resolvedDefaultLabel }

    fun selectScope(next: SelectedWidgetScope) {
        val previousDefault = defaultLabelFor(selectedScope)
        val nextDefault = defaultLabelFor(next)
        updateSelectedScope(next)
        hasSaveError = false
        if (!hasCustomLabel || labelText.trim().isEmpty() || labelText.trim() == previousDefault) {
            labelText = nextDefault
            hasCustomLabel = false
        }
    }

    fun performSave() {
        if (isSaving) return
        isSaving = true
        hasSaveError = false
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
            val saved =
                executeWidgetConfigSave(
                    persist = {
                        withContext(Dispatchers.IO) {
                            val manager = GlanceAppWidgetManager(context.applicationContext)
                            val glanceId = manager.getGlanceIdBy(appWidgetId)
                            PureMailWidgetUpdater.saveScopeAndRefreshWidget(
                                context = context.applicationContext,
                                glanceId = glanceId,
                                appWidgetId = appWidgetId,
                                scopeConfig = config,
                            )
                        }
                    },
                    onSuccess = {},
                    onFailure = { hasSaveError = true },
                )
            isSaving = false
            if (saved) {
                onSaved()
            }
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
                            bottom = if (hasSaveError) 180.dp else 112.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
                ) {
                    // 1. Live Widget Preview Card
                    item(key = "widget_preview") {
                        WidgetPreviewCard(
                            title = previewTitle,
                            unreadCount = previewUnreadCount,
                            threads = previewThreads,
                            isLoading = isLoadingPreview,
                            emptyTitle = stringResource(PureMailInboxWidget.emptyTitleResForScope(isPreviewInboxScope)),
                        )
                    }

                    if (showDeletedFolderNotice) {
                        item(key = "deleted_folder_notice") {
                            DeletedFolderNoticeBanner(
                                onDismiss = { showDeletedFolderNotice = false },
                            )
                        }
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
                                hasSaveError = false
                            },
                        )
                    }
                }

                // Bottom Sticky Save Action Area
                val surfaceColor = MaterialTheme.colorScheme.surface
                Column(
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
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    if (hasSaveError) {
                        SaveErrorBanner(
                            onRetry = ::performSave,
                            enabled = !isSaving,
                        )
                    }
                    Button(
                        onClick = ::performSave,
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
    isLoading: Boolean,
    emptyTitle: String,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
    StationeryPaperCard(
        shape = StationeryTileShape,
        modifier = modifier.fillMaxWidth(),
    ) {
        Surface(
            shape = StationeryInputShape,
            color =
                if (isLight) {
                    MaterialTheme.colorScheme.surfaceContainerLowest
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
            border = thingsPaperBorder(),
            shadowElevation = if (isLight) 2.dp else 0.dp,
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

                when {
                    isLoading -> {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.widget_config_preview_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    threads.isEmpty() -> {
                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }

                    else -> {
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
}

@Composable
private fun DeletedFolderNoticeBanner(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = thingsTodayYellowContainerColor()
    val contentColor = thingsOnTodayYellowContainerColor()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.5.dp, thingsTodayYellowColor().copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.widget_config_deleted_folder_notice),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            StationeryIconButton(
                onClick = onDismiss,
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.widget_config_dismiss_notice),
                iconSize = 18.dp,
                tint = contentColor,
            )
        }
    }
}

@Composable
private fun SaveErrorBanner(
    onRetry: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor = MaterialTheme.colorScheme.errorContainer
    val contentColor = MaterialTheme.colorScheme.onErrorContainer
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.widget_config_save_error),
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRetry,
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
            ) {
                Text(
                    text = stringResource(R.string.widget_action_retry),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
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
    StationeryPaperCard(
        shape = StationeryInputShape,
        border =
            if (selected) {
                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            } else {
                thingsPaperBorder()
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(StationeryInputShape)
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

    StationeryPaperCard(
        shape = StationeryInputShape,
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
                                .heightIn(min = StationeryMinTouchTarget)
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
    StationeryPaperCard(
        shape = StationeryInputShape,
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
            OutlinedTextField(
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
                shape = StationeryInputShape,
                colors = stationeryTextFieldColors(),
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
