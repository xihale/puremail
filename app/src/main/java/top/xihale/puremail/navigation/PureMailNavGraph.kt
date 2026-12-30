package top.xihale.puremail.navigation

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import top.xihale.puremail.feature.accounts.AddAccountCredentialsScreen
import top.xihale.puremail.feature.accounts.AddAccountProviderScreen
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.attachment.AttachmentNavQueue
import top.xihale.puremail.feature.attachment.AttachmentPreviewScreen
import top.xihale.puremail.feature.attachment.AttachmentQueueItem
import top.xihale.puremail.feature.attachment.resolveAttachmentQueue
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.compose.ComposeScreen
import top.xihale.puremail.feature.compose.formatAddressForPrefill
import top.xihale.puremail.feature.compose.formatScheduledSendTimestamp
import top.xihale.puremail.feature.inbox.BurstDigestScreen
import top.xihale.puremail.feature.inbox.DetailPaneTarget
import top.xihale.puremail.feature.inbox.MailboxScreen
import top.xihale.puremail.feature.onboarding.OnboardingScreen
import top.xihale.puremail.feature.onboarding.PermissionSetupScreen
import top.xihale.puremail.feature.outbox.OutboxScreen
import top.xihale.puremail.feature.search.SearchScope
import top.xihale.puremail.feature.search.SearchScreen
import top.xihale.puremail.feature.settings.AboutSettingsScreen
import top.xihale.puremail.feature.settings.AccessibilitySettingsScreen
import top.xihale.puremail.feature.settings.AccountDetailSettingsScreen
import top.xihale.puremail.feature.settings.AccountSyncSettingsScreen
import top.xihale.puremail.feature.settings.AccountsSettingsScreen
import top.xihale.puremail.feature.settings.AppearanceSettingsScreen
import top.xihale.puremail.feature.settings.BackupImportDialogs
import top.xihale.puremail.feature.settings.BackupSettingsScreen
import top.xihale.puremail.feature.settings.BlockedSendersScreen
import top.xihale.puremail.feature.settings.ComposeSettingsScreen
import top.xihale.puremail.feature.settings.HelpDiagnosticsScreen
import top.xihale.puremail.feature.settings.IdentitySettingsScreen
import top.xihale.puremail.feature.settings.InboxRuleEditorScreen
import top.xihale.puremail.feature.settings.InboxRulesSettingsScreen
import top.xihale.puremail.feature.settings.NotificationsSettingsScreen
import top.xihale.puremail.feature.settings.PushRelaySettingsScreen
import top.xihale.puremail.feature.settings.ReadingSettingsScreen
import top.xihale.puremail.feature.settings.SecuritySettingsScreen
import top.xihale.puremail.feature.settings.ServersSettingsScreen
import top.xihale.puremail.feature.settings.SettingsScreen
import top.xihale.puremail.feature.settings.SettingsViewModel
import top.xihale.puremail.feature.settings.StorageSettingsScreen
import top.xihale.puremail.feature.settings.TemplatesSettingsScreen
import top.xihale.puremail.feature.settings.rememberBackupImportController
import top.xihale.puremail.feature.settings.showInboxRuleRunResultSnackbar
import top.xihale.puremail.feature.thread.BulkAttachmentExporter
import top.xihale.puremail.feature.thread.MessageFileScreen
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadPagerScreen
import top.xihale.puremail.feature.thread.ThreadPagerViewModel
import top.xihale.puremail.feature.thread.ThreadQueueItem
import top.xihale.puremail.feature.thread.threadPagerViewModelExtras
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.PureMailLogo
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.ScheduledSendSnackbarVisuals
import top.xihale.puremail.ui.components.isTwoPaneLayout
import top.xihale.puremail.util.runSuspendCatching
import java.io.File

/**
 * Type-safe routes used inside the single-Activity [PureMailNavHost].
 */
@Serializable
sealed interface Route {
    @Serializable
    data object Onboarding : Route

    @Serializable
    data class PermissionSetup(
        val fromSettings: Boolean = false,
    ) : Route

    @Serializable
    data class AddAccount(
        val providerName: String = EmailProvider.GOOGLE.name,
    ) : Route

    @Serializable
    data class AddAccountCredentials(
        val providerName: String = EmailProvider.GOOGLE.name,
        val returnToCaller: Boolean = false,
    ) : Route

    @Serializable
    data object Mailbox : Route

    @Serializable
    data object Outbox : Route

    @Serializable
    data class Search(
        val mailboxId: String? = null,
        val scope: SearchScope? = null,
    ) : Route {
        val resolvedScope: SearchScope
            get() = scope ?: mailboxId?.let { SearchScope.SingleMailbox(it) } ?: SearchScope.AllMail
    }

    @Serializable
    data class Thread(
        val threadId: String,
        val mailboxId: String,
        val queueId: String? = null,
        val focusedEmailId: String? = null,
    ) : Route

    @Serializable
    data class BurstDigest(
        val bundleId: String,
        val streamKey: String,
        val streamLabel: String,
        val accountId: String,
        val mailboxId: String,
        val windowStart: Double,
        val windowEnd: Double,
        val categoryName: String? = null,
        val memberThreadIds: List<String> = emptyList(),
    ) : Route

    @Serializable
    data class MessageFile(
        val filePath: String,
    ) : Route

    @Serializable
    data class Attachment(
        val emailId: String? = null,
        val attachmentIndex: Int,
        val filename: String,
        val mimeType: String,
        val sizeBytes: Double = 0.0,
        val emlFilePath: String? = null,
        val queueId: String? = null,
    ) : Route

    @Serializable
    data class Compose(
        val mode: String = ComposeMode.NEW.name,
        val accountId: String? = null,
        val replyToEmailId: String? = null,
        val draftEmailId: String? = null,
        val threadId: String? = null,
        val mailboxId: String? = null,
        val mailtoUri: String? = null,
        val prefillSubject: String = "",
        val prefillBody: String = "",
    ) : Route

    @Serializable
    data object Settings : Route

    @Serializable
    data object SettingsAccounts : Route

    @Serializable
    data object SettingsTemplates : Route

    @Serializable
    data object SettingsInboxRules : Route

    @Serializable
    data class SettingsInboxRuleEditor(
        val ruleId: String? = null,
        val prefillAccountId: String? = null,
        val prefillSender: String? = null,
        val prefillSubject: String? = null,
        val prefillHasAttachment: Boolean = false,
    ) : Route

    @Serializable
    data class SettingsAccountDetail(
        val accountId: String,
    ) : Route

    @Serializable
    data class SettingsIdentity(
        val accountId: String,
    ) : Route

    @Serializable
    data class SettingsServers(
        val accountId: String,
    ) : Route

    @Serializable
    data class SettingsAccountSync(
        val accountId: String,
    ) : Route

    @Serializable
    data object SettingsAppearance : Route

    @Serializable
    data object SettingsReading : Route

    @Serializable
    data object SettingsCompose : Route

    @Serializable
    data object SettingsNotifications : Route

    @Serializable
    data object SettingsPushRelay : Route

    @Serializable
    data object SettingsAccessibility : Route

    @Serializable
    data object SettingsBackup : Route

    @Serializable
    data object SettingsSecurity : Route

    @Serializable
    data object SettingsBlockedSenders : Route

    @Serializable
    data object SettingsStorage : Route

    @Serializable
    data object SettingsHelpDiagnostics : Route

    @Serializable
    data object SettingsAbout : Route
}

/**
 * External intent / deep-link actions forwarded from [top.xihale.puremail.MainActivity].
 */
sealed interface AppLaunchAction {
    data class OAuthCallback(
        val url: String,
    ) : AppLaunchAction

    data class OpenCompose(
        val params: ComposeInitialParams,
    ) : AppLaunchAction

    data class OpenThread(
        val threadId: String,
        val mailboxId: String,
        val emailId: String? = null,
    ) : AppLaunchAction

    data class OpenDigest(
        val accountId: String,
        val mailboxId: String,
        val streamKey: String,
        val streamLabel: String,
        val threadIds: List<String>,
        val windowStart: Double = 0.0,
        val windowEnd: Double = windowStart,
    ) : AppLaunchAction

    data class OpenMessageFile(
        val filePath: String,
    ) : AppLaunchAction

    data class OpenSearch(
        val mailboxId: String? = null,
    ) : AppLaunchAction

    data class OpenInbox(
        val mailboxId: String? = null,
        val accountId: String? = null,
    ) : AppLaunchAction

    data object OpenOutbox : AppLaunchAction
}

/**
 * Single-Activity Compose navigation host implementing the Material 3 predictive back spec
 * via [PredictiveBackNavContainer] (strict z-order, 0.90x scale, dynamic rounded corners,
 * `(W/20)-8dp` shift, and scrim over the revealed previous page).
 */
@Composable
fun PureMailNavHost(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    secretStore: SecretStore,
    pendingAction: AppLaunchAction?,
    onActionConsumed: () -> Unit,
    onSetupGuideCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    diagnosticLogStore: DiagnosticLogStore? = null,
    bulkAttachmentExporter: BulkAttachmentExporter? = null,
) {
    val context = LocalContext.current
    val resolvedDiagnosticLogStore =
        remember(diagnosticLogStore, context) {
            diagnosticLogStore
                ?: (context.applicationContext as? top.xihale.puremail.PureMailApp)?.container?.diagnosticLogStore
                ?: DiagnosticLogStore()
        }
    val resolvedBulkAttachmentExporter =
        remember(bulkAttachmentExporter, mailRepository, context) {
            bulkAttachmentExporter
                ?: (context.applicationContext as? top.xihale.puremail.PureMailApp)
                    ?.container
                    ?.takeIf { it.mailRepository === mailRepository }
                    ?.bulkAttachmentExporter
        }
    val reduceMotion = LocalReduceMotion.current
    val settingsViewModelOwner = LocalViewModelStoreOwner.current

    val navViewModel: PureMailNavViewModel =
        if (settingsViewModelOwner != null) {
            viewModel(
                viewModelStoreOwner = settingsViewModelOwner,
                factory =
                    PureMailNavViewModel.factory {
                        when {
                            mailRepository.accounts.value.isEmpty() -> {
                                Route.Onboarding
                            }

                            !settingsRepository.settings.value.setupGuideCompleted -> {
                                Route.PermissionSetup(fromSettings = false)
                            }

                            else -> {
                                Route.Mailbox
                            }
                        }
                    },
            )
        } else {
            viewModel(
                factory =
                    PureMailNavViewModel.factory {
                        when {
                            mailRepository.accounts.value.isEmpty() -> {
                                Route.Onboarding
                            }

                            !settingsRepository.settings.value.setupGuideCompleted -> {
                                Route.PermissionSetup(fromSettings = false)
                            }

                            else -> {
                                Route.Mailbox
                            }
                        }
                    },
            )
        }
    val controller = navViewModel.controller
    val isTwoPane = isTwoPaneLayout()
    val currentIsTwoPane by rememberUpdatedState(isTwoPane)
    val twoPaneTriageHandlerRef = remember { mutableStateOf<((ThreadQueueItem) -> Unit)?>(null) }
    val twoPaneLayout = resolveTwoPaneStackLayout(controller.entries, isTwoPane)
    val activeDetailTarget = resolveActiveMailboxDetailTarget(twoPaneLayout)
    val suspendDetailReconciliation =
        twoPaneLayout != null &&
            twoPaneLayout.detailEntry != null &&
            !twoPaneLayout.isDirectMailboxDetail

    val navigateTo: (Route) -> Unit =
        remember(controller) {
            { route -> controller.push(route) }
        }
    val navigateBack: () -> Unit =
        remember(controller) {
            { controller.pop() }
        }
    val openDetailFromMailbox: (Route) -> Unit =
        remember(controller) {
            { detailRoute ->
                openDetailRoute(
                    controller = controller,
                    detailRoute = detailRoute,
                    isTwoPane = currentIsTwoPane,
                )
            }
        }
    val openThreadFromSearch: (Route.Thread) -> Unit =
        remember(controller) {
            { threadRoute ->
                openSearchResultThread(
                    controller = controller,
                    threadRoute = threadRoute,
                )
            }
        }
    val clearDetail: () -> Unit =
        remember(controller) {
            {
                clearDirectMailboxDetail(controller)
            }
        }
    val reconcileDetailThread: (ThreadQueueItem?) -> Unit =
        remember(controller) {
            { nextItem ->
                reconcileDirectMailboxDetailThread(
                    controller = controller,
                    nextItem = nextItem,
                )
            }
        }
    val resetToRoot: () -> Unit =
        remember(controller, mailRepository, settingsRepository) {
            {
                val target =
                    when {
                        mailRepository.accounts.value.isEmpty() -> {
                            Route.Onboarding
                        }

                        !settingsRepository.settings.value.setupGuideCompleted -> {
                            Route.PermissionSetup(fromSettings = false)
                        }

                        else -> {
                            Route.Mailbox
                        }
                    }
                controller.reset(target)
            }
        }

    val undoSendReopen by RouteLaunchState.pendingUndoSendReopen.collectAsStateWithLifecycle()
    LaunchedEffect(undoSendReopen) {
        val params = undoSendReopen ?: return@LaunchedEffect
        RouteLaunchState.pendingUndoSendReopen.value = null
        RouteLaunchState.pendingComposePrefill = params
        navigateTo(
            Route.Compose(
                mode = params.mode.name,
                accountId = params.accountId,
                replyToEmailId = params.replyToEmailId,
                draftEmailId = params.draftEmailId,
                threadId = params.threadId,
                mailboxId = params.mailboxId,
                mailtoUri = params.mailtoUri,
                prefillSubject = params.prefillSubject,
                prefillBody = params.prefillBody,
            ),
        )
    }

    LaunchedEffect(pendingAction) {
        val action = pendingAction ?: return@LaunchedEffect
        when (action) {
            is AppLaunchAction.OAuthCallback -> {
                handleOAuthCallbackAction(
                    callbackUrl = action.url,
                    controller = controller,
                )
            }

            is AppLaunchAction.OpenCompose -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    RouteLaunchState.pendingComposePrefill = action.params
                    navigateTo(
                        Route.Compose(
                            mode = action.params.mode.name,
                            accountId = action.params.accountId,
                            replyToEmailId = action.params.replyToEmailId,
                            draftEmailId = action.params.draftEmailId,
                            threadId = action.params.threadId,
                            mailboxId = action.params.mailboxId,
                            mailtoUri = action.params.mailtoUri,
                            prefillSubject = action.params.prefillSubject,
                            prefillBody = action.params.prefillBody,
                        ),
                    )
                }
            }

            is AppLaunchAction.OpenThread -> {
                val focusedEmailId =
                    if (settingsRepository.settings.value.conversationView) {
                        null
                    } else {
                        action.emailId?.takeIf { it.isNotBlank() }
                    }
                openDetailRoute(
                    controller = controller,
                    detailRoute =
                        Route.Thread(
                            threadId = action.threadId,
                            mailboxId = action.mailboxId,
                            focusedEmailId = focusedEmailId,
                        ),
                    isTwoPane = currentIsTwoPane,
                )
            }

            is AppLaunchAction.OpenDigest -> {
                if (mailRepository.accounts.value.isNotEmpty() || action.accountId.isNotBlank()) {
                    val bundleId =
                        buildDigestBundleId(
                            accountId = action.accountId,
                            streamKey = action.streamKey,
                            threadIds = action.threadIds,
                        )
                    openDetailRoute(
                        controller = controller,
                        detailRoute =
                            Route.BurstDigest(
                                bundleId = bundleId,
                                streamKey = action.streamKey,
                                streamLabel = action.streamLabel,
                                accountId = action.accountId,
                                mailboxId = action.mailboxId,
                                windowStart = action.windowStart,
                                windowEnd = action.windowEnd,
                                memberThreadIds = action.threadIds,
                            ),
                        isTwoPane = currentIsTwoPane,
                    )
                }
            }

            is AppLaunchAction.OpenMessageFile -> {
                navigateTo(Route.MessageFile(filePath = action.filePath))
            }

            is AppLaunchAction.OpenSearch -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    navigateTo(Route.Search(mailboxId = action.mailboxId))
                }
            }

            is AppLaunchAction.OpenInbox -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    val targetMailboxId =
                        action.mailboxId
                            ?.takeIf { id -> mailRepository.mailboxes.value.any { it.id == id } }
                    val targetScope =
                        if (targetMailboxId != null) {
                            ThreadScope.Mailbox(targetMailboxId)
                        } else {
                            ThreadScope.Unified
                        }
                    RouteLaunchState.pendingMailboxScope.value = targetScope
                    resetToRoot()
                }
            }

            AppLaunchAction.OpenOutbox -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    navigateTo(Route.Outbox)
                }
            }
        }
        onActionConsumed()
    }

    val rootSnackbarHostState = remember { SnackbarHostState() }
    val rootSnackbarScope = rememberCoroutineScope()
    val rootResources = LocalResources.current
    val onShowInboxRuleRunResult: (InboxRuleRunResult) -> Unit = { result ->
        showInboxRuleRunResultSnackbar(
            scope = rootSnackbarScope,
            snackbarHostState = rootSnackbarHostState,
            resources = rootResources,
            result = result,
            onUndo = { entries ->
                runSuspendCatching { mailRepository.undoInboxRuleRun(entries) }
            },
        )
    }
    RootSendConfirmationEffect(
        mailRepository = mailRepository,
        settingsRepository = settingsRepository,
        snackbarHostState = rootSnackbarHostState,
    )

    Box(modifier = modifier.fillMaxSize()) {
        PredictiveBackNavContainer(
            controller = controller,
            reduceMotion = reduceMotion,
            isTwoPane = isTwoPane,
            emptyDetailContent = { TwoPaneEmptyDetailPlaceholder() },
            modifier = Modifier.fillMaxSize(),
        ) { route, isInTwoPaneDetail, twoPaneDetailPane ->
            PureMailRouteContent(
                route = route,
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                secretStore = secretStore,
                onNavigate = navigateTo,
                onNavigateBack = {
                    if (route is Route.PermissionSetup && !route.fromSettings) {
                        onSetupGuideCompleted()
                        resetToRoot()
                    } else {
                        navigateBack()
                    }
                },
                onResetToRoot = resetToRoot,
                settingsViewModelOwner = settingsViewModelOwner,
                diagnosticLogStore = resolvedDiagnosticLogStore,
                bulkAttachmentExporter = resolvedBulkAttachmentExporter,
                isInTwoPaneDetail = isInTwoPaneDetail,
                twoPaneDetailPane = twoPaneDetailPane,
                activeDetailTarget = activeDetailTarget,
                suspendDetailReconciliation = suspendDetailReconciliation,
                onOpenDetailFromMailbox = openDetailFromMailbox,
                onOpenThreadFromSearch = openThreadFromSearch,
                onClearDetail = clearDetail,
                onReconcileDetailThread = reconcileDetailThread,
                onRegisterTwoPaneTriageHandler = { handler -> twoPaneTriageHandlerRef.value = handler },
                onTwoPaneTriageCompleted = { item ->
                    val handler = twoPaneTriageHandlerRef.value
                    if (handler != null) {
                        handler(item)
                    } else {
                        navigateBack()
                    }
                },
                onShowInboxRuleRunResult = onShowInboxRuleRunResult,
            )
        }

        PureMailSnackbarHost(
            hostState = rootSnackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 84.dp),
        )
    }
}

@Composable
private fun TwoPaneEmptyDetailPlaceholder() {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(OpenMailboxSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md, Alignment.CenterVertically),
    ) {
        PureMailLogo(size = 44.dp)
        Text(
            text = stringResource(top.xihale.puremail.R.string.inbox_select_conversation),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun RootSendConfirmationEffect(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    snackbarHostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val latestSettings by rememberUpdatedState(settings)

    // Outgoing message queued snackbar (from Compose)
    LaunchedEffect(mailRepository, snackbarHostState) {
        mailRepository.sendQueuedEvents.collect {
            snackbarHostState.showSnackbar(
                message = resources.getString(R.string.compose_queued_snackbar),
                duration = SnackbarDuration.Short,
            )
        }
    }

    // Scheduled send confirmation snackbar with Undo action (from Compose across all entry points)
    LaunchedEffect(mailRepository, snackbarHostState) {
        mailRepository.scheduledSendEvents.collect { event ->
            val formattedTime =
                formatScheduledSendTimestamp(
                    epochMillis = event.scheduledAtMillis,
                    timeFormat = latestSettings.timeFormat,
                    is24HourSystem = DateFormat.is24HourFormat(context),
                )
            val result =
                snackbarHostState.showSnackbar(
                    ScheduledSendSnackbarVisuals(
                        message = resources.getString(R.string.schedule_send_snackbar, formattedTime),
                        actionLabel = resources.getString(R.string.schedule_send_snackbar_undo),
                        duration = SnackbarDuration.Long,
                    ),
                )
            if (result == SnackbarResult.ActionPerformed) {
                val attachmentDir =
                    File(context.cacheDir, "outbox_edit_attachments")
                        .apply { mkdirs() }
                        .absolutePath
                try {
                    mailRepository.cancelScheduledSend(event.opId, attachmentDir)
                    snackbarHostState.showSnackbar(
                        message = resources.getString(R.string.schedule_send_snackbar_undone),
                        duration = SnackbarDuration.Short,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    snackbarHostState.showSnackbar(
                        message = resources.getString(R.string.schedule_send_snackbar_undo_failed),
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        }
    }
}

/**
 * Renders a single [Route] inside [PureMailNavHost].
 */
@Composable
fun PureMailRouteContent(
    route: Route,
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    secretStore: SecretStore,
    onNavigate: (Route) -> Unit,
    onNavigateBack: () -> Unit,
    onResetToRoot: () -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModelOwner: ViewModelStoreOwner? = null,
    diagnosticLogStore: DiagnosticLogStore? = null,
    bulkAttachmentExporter: BulkAttachmentExporter? = null,
    isInTwoPaneDetail: Boolean = false,
    twoPaneDetailPane: (@Composable () -> Unit)? = null,
    activeDetailTarget: DetailPaneTarget? = null,
    suspendDetailReconciliation: Boolean = false,
    onOpenDetailFromMailbox: (Route) -> Unit = onNavigate,
    onOpenThreadFromSearch: (Route.Thread) -> Unit = onNavigate,
    onClearDetail: () -> Unit = {},
    onReconcileDetailThread: ((ThreadQueueItem?) -> Unit)? = null,
    onRegisterTwoPaneTriageHandler: (((ThreadQueueItem) -> Unit)?) -> Unit = {},
    onTwoPaneTriageCompleted: ((ThreadQueueItem) -> Unit)? = null,
    onShowInboxRuleRunResult: ((InboxRuleRunResult) -> Unit)? = null,
) {
    val context = LocalContext.current
    val resolvedDiagnosticLogStore =
        remember(diagnosticLogStore, context) {
            diagnosticLogStore
                ?: (context.applicationContext as? top.xihale.puremail.PureMailApp)?.container?.diagnosticLogStore
                ?: DiagnosticLogStore()
        }
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
    ) {
        when (route) {
            Route.Onboarding -> {
                val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
                val settings by settingsRepository.settings.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }
                val importController =
                    rememberBackupImportController(
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        secretStore = secretStore,
                        snackbarHostState = snackbarHostState,
                        onRestoreCompletedWithAccounts = onResetToRoot,
                    )
                OnboardingScreen(
                    onSelectProvider = { provider ->
                        onNavigate(Route.AddAccount(provider.name))
                    },
                    onImportBackup = { importController.launchPicker() },
                    isImportingBackup = importController.isBusy,
                    snackbarHostState = snackbarHostState,
                )
                BackupImportDialogs(
                    controller = importController,
                    hasExistingAccounts = accounts.isNotEmpty(),
                    showResultInDialog = true,
                    timeFormat = settings.timeFormat,
                    onOpenAddAccount = { provider ->
                        onNavigate(
                            Route.AddAccountCredentials(
                                providerName = provider.name,
                                returnToCaller = true,
                            ),
                        )
                    },
                    onContinueToInbox = onResetToRoot,
                )
            }

            is Route.PermissionSetup -> {
                PermissionSetupScreen(
                    settingsRepository = settingsRepository,
                    fromSettings = route.fromSettings,
                    onOpenPushRelay = { onNavigate(Route.SettingsPushRelay) },
                    onCompleted = onNavigateBack,
                    onNavigateBack = if (route.fromSettings) onNavigateBack else null,
                )
            }

            is Route.AddAccount -> {
                AddAccountProviderScreen(
                    onNavigateBack = onNavigateBack,
                    onSelectProvider = { provider ->
                        onNavigate(Route.AddAccountCredentials(provider.name))
                    },
                )
            }

            is Route.AddAccountCredentials -> {
                val initialProvider =
                    runCatching { EmailProvider.valueOf(route.providerName) }
                        .getOrDefault(EmailProvider.GOOGLE)
                val oauthCallbackUrl by RouteLaunchState.pendingOAuthCallback.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) {
                    RouteLaunchState.pendingReauthAccountId = null
                }
                AddAccountCredentialsScreen(
                    mailRepository = mailRepository,
                    initialProvider = initialProvider,
                    oauthCallbackUrl = oauthCallbackUrl,
                    onOAuthCallbackConsumed = {
                        RouteLaunchState.pendingOAuthCallback.value = null
                        RouteLaunchState.pendingOAuthProviderName = null
                        RouteLaunchState.pendingOAuthReturnToCaller = false
                    },
                    onNavigateBack = {
                        RouteLaunchState.pendingOAuthProviderName = null
                        RouteLaunchState.pendingOAuthReturnToCaller = false
                        onNavigateBack()
                    },
                    onAccountAdded = {
                        RouteLaunchState.pendingOAuthProviderName = null
                        RouteLaunchState.pendingOAuthReturnToCaller = false
                        if (route.returnToCaller) {
                            onNavigateBack()
                        } else {
                            onResetToRoot()
                        }
                    },
                )
            }

            Route.Mailbox -> {
                MailboxScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onOpenThread = { threadId, mailboxId, queue ->
                        val queueId = RouteLaunchState.registerThreadQueue(queue)
                        val selectedFocusedEmailId = queue.items.getOrNull(queue.initialIndex)?.focusedEmailId
                        onOpenDetailFromMailbox(
                            Route.Thread(
                                threadId = threadId,
                                mailboxId = mailboxId,
                                queueId = queueId,
                                focusedEmailId = selectedFocusedEmailId,
                            ),
                        )
                    },
                    onOpenBurstDigest = { bundle, category ->
                        onOpenDetailFromMailbox(
                            Route.BurstDigest(
                                bundleId = bundle.bundleId,
                                streamKey = bundle.streamKey,
                                streamLabel = bundle.streamLabel,
                                accountId = bundle.accountId,
                                mailboxId = bundle.mailboxId,
                                windowStart = bundle.windowStart,
                                windowEnd = bundle.windowEnd,
                                categoryName = category?.name,
                            ),
                        )
                    },
                    onOpenSearch = { searchScope ->
                        onNavigate(Route.Search(scope = searchScope))
                    },
                    onOpenCompose = { accountId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(Route.Compose(accountId = accountId))
                    },
                    onEditDraft = { draftEmailId, accountId, threadId, mailboxId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.EDIT_DRAFT.name,
                                accountId = accountId,
                                draftEmailId = draftEmailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onEditLocalDraft = { localDraft ->
                        RouteLaunchState.pendingComposePrefill =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = localDraft.accountId,
                                draftEmailId = localDraft.draftEmailId,
                                localDraftId = localDraft.id,
                            )
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.EDIT_DRAFT.name,
                                accountId = localDraft.accountId,
                                draftEmailId = localDraft.draftEmailId,
                            ),
                        )
                    },
                    onAddAccount = {
                        onNavigate(Route.AddAccount(EmailProvider.GOOGLE.name))
                    },
                    onReconnectAccount = { accountId ->
                        onNavigate(Route.SettingsAccountDetail(accountId = accountId))
                    },
                    onOpenSettings = {
                        onNavigate(Route.Settings)
                    },
                    onOpenHelpDiagnostics = {
                        onNavigate(Route.SettingsHelpDiagnostics)
                    },
                    onOpenOutbox = {
                        onNavigate(Route.Outbox)
                    },
                    onReply = { threadId, mailboxId, emailId, replyAll ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = if (replyAll) ComposeMode.REPLY_ALL.name else ComposeMode.REPLY.name,
                                replyToEmailId = emailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onForward = { threadId, mailboxId, emailId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.FORWARD.name,
                                replyToEmailId = emailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onOpenAttachment = { emailId, attachment, queue ->
                        val queueId =
                            if (queue.items.size > 1) {
                                RouteLaunchState.registerAttachmentQueue(queue)
                            } else {
                                null
                            }
                        onNavigate(
                            Route.Attachment(
                                emailId = emailId,
                                attachmentIndex = attachment.index,
                                filename = attachment.filename,
                                mimeType = attachment.mimeType,
                                sizeBytes = attachment.size,
                                queueId = queueId,
                            ),
                        )
                    },
                    activeDetailTarget = activeDetailTarget,
                    suspendDetailReconciliation = suspendDetailReconciliation,
                    twoPaneDetailPane = twoPaneDetailPane,
                    onClearDetail = onClearDetail,
                    onReconcileDetailThread = onReconcileDetailThread,
                    onRegisterTwoPaneTriageHandler = onRegisterTwoPaneTriageHandler,
                )
            }

            Route.Outbox -> {
                OutboxScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onBack = onNavigateBack,
                    onOpenCompose = { accountId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(Route.Compose(accountId = accountId))
                    },
                    onEditDraft = { opId, draft ->
                        val params =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                accountId = draft.accountId,
                                outboxOpId = opId,
                                prefillTo = draft.to.map(::formatAddressForPrefill),
                                prefillCc = draft.cc.map(::formatAddressForPrefill),
                                prefillBcc = draft.bcc.map(::formatAddressForPrefill),
                                prefillSubject = draft.subject,
                                prefillBody = draft.bodyText,
                                prefillBodyHtml = draft.bodyHtml,
                                prefillFromEmail = draft.from?.email,
                                prefillFromName = draft.from?.name,
                                sharedAttachments = draft.attachments,
                                prefillFollowUpAtMillis = draft.followUpAt,
                            )
                        RouteLaunchState.pendingComposePrefill = params
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.NEW.name,
                                accountId = draft.accountId,
                                prefillSubject = draft.subject,
                                prefillBody = draft.bodyText,
                            ),
                        )
                    },
                    onReconnectAccount = { accountId ->
                        onNavigate(Route.SettingsAccountDetail(accountId = accountId))
                    },
                )
            }

            is Route.Search -> {
                SearchScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    initialScope = route.resolvedScope,
                    onBack = onNavigateBack,
                    onOpenThread = { threadId, mailboxId, queue ->
                        val queueId = RouteLaunchState.registerThreadQueue(queue)
                        val focusedEmailId = queue.items.getOrNull(queue.initialIndex)?.focusedEmailId
                        onOpenThreadFromSearch(
                            Route.Thread(
                                threadId = threadId,
                                mailboxId = mailboxId,
                                queueId = queueId,
                                focusedEmailId = focusedEmailId,
                            ),
                        )
                    },
                )
            }

            is Route.Thread -> {
                val pagerViewModel: ThreadPagerViewModel =
                    viewModel(
                        key = "thread_pager_${route.queueId ?: "${route.mailboxId}:${route.threadId}:${route.focusedEmailId.orEmpty()}"}",
                        factory =
                            ThreadPagerViewModel.factory(
                                initialQueueProvider = {
                                    RouteLaunchState.getThreadQueue(route.queueId)
                                        ?: ThreadNavQueue.single(
                                            threadId = route.threadId,
                                            mailboxId = route.mailboxId,
                                            focusedEmailId = route.focusedEmailId,
                                        )
                                },
                            ),
                        extras = threadPagerViewModelExtras(),
                    )
                ThreadPagerScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    pagerViewModel = pagerViewModel,
                    onBack = onNavigateBack,
                    onReply = { threadId, mailboxId, emailId, replyAll ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = if (replyAll) ComposeMode.REPLY_ALL.name else ComposeMode.REPLY.name,
                                replyToEmailId = emailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onForward = { threadId, mailboxId, emailId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.FORWARD.name,
                                replyToEmailId = emailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onForwardAsAttachment = { threadId, mailboxId, emailId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.FORWARD_AS_ATTACHMENT.name,
                                replyToEmailId = emailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onEditDraft = { draftEmailId, accountId, threadId, mailboxId ->
                        RouteLaunchState.pendingComposePrefill = null
                        onNavigate(
                            Route.Compose(
                                mode = ComposeMode.EDIT_DRAFT.name,
                                accountId = accountId,
                                draftEmailId = draftEmailId,
                                threadId = threadId,
                                mailboxId = mailboxId,
                            ),
                        )
                    },
                    onCreateRule = { accountId, senderEmail, subject, hasAttachment ->
                        onNavigate(
                            Route.SettingsInboxRuleEditor(
                                prefillAccountId = accountId,
                                prefillSender = senderEmail,
                                prefillSubject = subject,
                                prefillHasAttachment = hasAttachment,
                            ),
                        )
                    },
                    onOpenAttachment = { emailId, attachment, queue ->
                        val queueId =
                            if (queue.items.size > 1) {
                                RouteLaunchState.registerAttachmentQueue(queue)
                            } else {
                                null
                            }
                        onNavigate(
                            Route.Attachment(
                                emailId = emailId,
                                attachmentIndex = attachment.index,
                                filename = attachment.filename,
                                mimeType = attachment.mimeType,
                                sizeBytes = attachment.size,
                                queueId = queueId,
                            ),
                        )
                    },
                    isTwoPaneDetail = isInTwoPaneDetail,
                    onTwoPaneTriageCompleted =
                        if (isInTwoPaneDetail && onTwoPaneTriageCompleted != null) {
                            { item, _ -> onTwoPaneTriageCompleted(item) }
                        } else {
                            null
                        },
                    bulkAttachmentExporter = bulkAttachmentExporter,
                )
            }

            is Route.BurstDigest -> {
                val fallbackLabel =
                    route.streamLabel.ifBlank {
                        stringResource(top.xihale.puremail.R.string.notif_digest_default_label)
                    }
                BurstDigestScreen(
                    accountId = route.accountId,
                    mailboxId = route.mailboxId,
                    streamKey = route.streamKey,
                    bundleId = route.bundleId,
                    category = Category.entries.firstOrNull { it.name == route.categoryName },
                    initialStreamLabel = fallbackLabel,
                    initialWindowStart = route.windowStart,
                    initialWindowEnd = route.windowEnd,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    showBackButton = !isInTwoPaneDetail,
                    showCloseButton = isInTwoPaneDetail,
                    initialMemberThreadIds = route.memberThreadIds,
                    onOpenThread = { threadId, mailboxId, queue ->
                        val queueId = RouteLaunchState.registerThreadQueue(queue)
                        val focusedEmailId = queue.items.getOrNull(queue.initialIndex)?.focusedEmailId
                        onNavigate(
                            Route.Thread(
                                threadId = threadId,
                                mailboxId = mailboxId,
                                queueId = queueId,
                                focusedEmailId = focusedEmailId,
                            ),
                        )
                    },
                    onBack = onNavigateBack,
                    onBundleDissolved = onNavigateBack,
                )
            }

            is Route.MessageFile -> {
                val settings by settingsRepository.settings.collectAsStateWithLifecycle()
                MessageFileScreen(
                    mailRepository = mailRepository,
                    filePath = route.filePath,
                    settings = settings,
                    bulkAttachmentExporter = bulkAttachmentExporter,
                    onBack = onNavigateBack,
                    onOpenAttachment = { emlPath, attachment, queue ->
                        val queueId =
                            if (queue.items.size > 1) {
                                RouteLaunchState.registerAttachmentQueue(queue)
                            } else {
                                null
                            }
                        onNavigate(
                            Route.Attachment(
                                emailId = null,
                                attachmentIndex = attachment.index,
                                filename = attachment.filename,
                                mimeType = attachment.mimeType,
                                sizeBytes = attachment.size,
                                emlFilePath = emlPath,
                                queueId = queueId,
                            ),
                        )
                    },
                )
            }

            is Route.Attachment -> {
                val attachmentQueue =
                    remember(route.queueId, route.emailId, route.emlFilePath, route.attachmentIndex) {
                        resolveAttachmentQueue(
                            registeredQueue = RouteLaunchState.getAttachmentQueue(route.queueId),
                            fallbackItem =
                                AttachmentQueueItem(
                                    emailId = route.emailId,
                                    emlFilePath = route.emlFilePath,
                                    attachmentIndex = route.attachmentIndex,
                                    filename = route.filename,
                                    mimeType = route.mimeType,
                                    sizeBytes = route.sizeBytes,
                                ),
                        )
                    }
                AttachmentPreviewScreen(
                    mailRepository = mailRepository,
                    emailId = route.emailId,
                    attachmentIndex = route.attachmentIndex,
                    filename = route.filename,
                    mimeType = route.mimeType,
                    sizeBytes = route.sizeBytes,
                    emlFilePath = route.emlFilePath,
                    queue = attachmentQueue,
                    onBack = onNavigateBack,
                )
            }

            is Route.Compose -> {
                val mode = runCatching { ComposeMode.valueOf(route.mode) }.getOrDefault(ComposeMode.NEW)
                val richPrefill = remember(route) { RouteLaunchState.pendingComposePrefill }
                LaunchedEffect(richPrefill) {
                    if (richPrefill != null && RouteLaunchState.pendingComposePrefill === richPrefill) {
                        RouteLaunchState.pendingComposePrefill = null
                    }
                }
                val initialParams =
                    richPrefill ?: ComposeInitialParams(
                        mode = mode,
                        accountId = route.accountId,
                        replyToEmailId = route.replyToEmailId,
                        draftEmailId = route.draftEmailId,
                        threadId = route.threadId,
                        mailboxId = route.mailboxId,
                        mailtoUri = route.mailtoUri,
                        prefillSubject = route.prefillSubject,
                        prefillBody = route.prefillBody,
                        sharedAttachments = emptyList<OutgoingAttachment>(),
                    )
                ComposeScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    initialParams = initialParams,
                    onNavigateBack = onNavigateBack,
                    onManageTemplates = { onNavigate(Route.SettingsTemplates) },
                )
            }

            Route.Settings -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                SettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenAccounts = { onNavigate(Route.SettingsAccounts) },
                    onOpenAppearance = { onNavigate(Route.SettingsAppearance) },
                    onOpenReading = { onNavigate(Route.SettingsReading) },
                    onOpenCompose = { onNavigate(Route.SettingsCompose) },
                    onOpenNotifications = { onNavigate(Route.SettingsNotifications) },
                    onOpenPushRelay = { onNavigate(Route.SettingsPushRelay) },
                    onOpenAccessibility = { onNavigate(Route.SettingsAccessibility) },
                    onOpenBackup = { onNavigate(Route.SettingsBackup) },
                    onOpenSecurity = { onNavigate(Route.SettingsSecurity) },
                    onOpenStorage = { onNavigate(Route.SettingsStorage) },
                    onOpenHelpDiagnostics = { onNavigate(Route.SettingsHelpDiagnostics) },
                    onOpenTemplates = { onNavigate(Route.SettingsTemplates) },
                    onOpenInboxRules = { onNavigate(Route.SettingsInboxRules) },
                    onOpenAbout = { onNavigate(Route.SettingsAbout) },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsAccounts -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                AccountsSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenAccountDetail = { accountId ->
                        onNavigate(Route.SettingsAccountDetail(accountId = accountId))
                    },
                    onAddAccount = {
                        onNavigate(Route.AddAccount(EmailProvider.GOOGLE.name))
                    },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsTemplates -> {
                TemplatesSettingsScreen(
                    mailRepository = mailRepository,
                    onNavigateBack = onNavigateBack,
                )
            }

            Route.SettingsInboxRules -> {
                InboxRulesSettingsScreen(
                    mailRepository = mailRepository,
                    onNavigateBack = onNavigateBack,
                    onCreateRule = {
                        onNavigate(Route.SettingsInboxRuleEditor())
                    },
                    onEditRule = { ruleId ->
                        onNavigate(Route.SettingsInboxRuleEditor(ruleId = ruleId))
                    },
                    onShowRunResult = onShowInboxRuleRunResult,
                )
            }

            is Route.SettingsInboxRuleEditor -> {
                InboxRuleEditorScreen(
                    mailRepository = mailRepository,
                    onNavigateBack = onNavigateBack,
                    ruleId = route.ruleId,
                    prefillAccountId = route.prefillAccountId,
                    prefillSender = route.prefillSender,
                    prefillSubject = route.prefillSubject,
                    prefillHasAttachment = route.prefillHasAttachment,
                    onShowRunResult = onShowInboxRuleRunResult,
                )
            }

            is Route.SettingsAccountDetail -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                val reauthCallback by RouteLaunchState.pendingReauthCallback.collectAsStateWithLifecycle()
                val matchingReauthUrl =
                    reauthCallback
                        ?.takeIf { it.first == route.accountId }
                        ?.second
                AccountDetailSettingsScreen(
                    accountId = route.accountId,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenIdentity = { id -> onNavigate(Route.SettingsIdentity(id)) },
                    onOpenServers = { id -> onNavigate(Route.SettingsServers(id)) },
                    onOpenSyncFolders = { id -> onNavigate(Route.SettingsAccountSync(id)) },
                    reauthCallbackUrl = matchingReauthUrl,
                    onReauthStarted = { id ->
                        RouteLaunchState.pendingOAuthProviderName = null
                        RouteLaunchState.pendingOAuthReturnToCaller = false
                        RouteLaunchState.pendingReauthAccountId = id
                    },
                    onReauthCallbackConsumed = { RouteLaunchState.pendingReauthCallback.value = null },
                    viewModel = settingsViewModel,
                )
            }

            is Route.SettingsIdentity -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                IdentitySettingsScreen(
                    accountId = route.accountId,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            is Route.SettingsServers -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                ServersSettingsScreen(
                    accountId = route.accountId,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            is Route.SettingsAccountSync -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                AccountSyncSettingsScreen(
                    accountId = route.accountId,
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsAppearance -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                AppearanceSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsReading -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                ReadingSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsCompose -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                ComposeSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenTemplates = { onNavigate(Route.SettingsTemplates) },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsNotifications -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                NotificationsSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenPushRelay = { onNavigate(Route.SettingsPushRelay) },
                    onOpenSetupGuide = { onNavigate(Route.PermissionSetup(fromSettings = true)) },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsPushRelay -> {
                PushRelaySettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    secretStore = secretStore,
                    onNavigateBack = onNavigateBack,
                )
            }

            Route.SettingsAccessibility -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                AccessibilitySettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenReadingTextSize = { onNavigate(Route.SettingsReading) },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsBackup -> {
                BackupSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    secretStore = secretStore,
                    onNavigateBack = onNavigateBack,
                    onOpenAddAccount = { provider ->
                        onNavigate(
                            Route.AddAccountCredentials(
                                providerName = provider.name,
                                returnToCaller = true,
                            ),
                        )
                    },
                )
            }

            Route.SettingsSecurity -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                SecuritySettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    onOpenBlockedSenders = { onNavigate(Route.SettingsBlockedSenders) },
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsBlockedSenders -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                BlockedSendersScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsStorage -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                StorageSettingsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsHelpDiagnostics -> {
                val settingsViewModel = rememberActivitySettingsViewModel(mailRepository, settingsRepository, settingsViewModelOwner)
                HelpDiagnosticsScreen(
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    diagnosticLogStore = resolvedDiagnosticLogStore,
                    onNavigateBack = onNavigateBack,
                    viewModel = settingsViewModel,
                )
            }

            Route.SettingsAbout -> {
                AboutSettingsScreen(
                    onNavigateBack = onNavigateBack,
                )
            }
        }
    }
}

@Composable
private fun rememberActivitySettingsViewModel(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    owner: ViewModelStoreOwner? = null,
): SettingsViewModel =
    if (owner != null) {
        viewModel(
            viewModelStoreOwner = owner,
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        )
    } else {
        viewModel(
            factory = SettingsViewModel.factory(mailRepository, settingsRepository),
        )
    }

internal fun handleOAuthCallbackAction(
    callbackUrl: String,
    controller: PureMailBackStackController,
) {
    val reauthAccountId = RouteLaunchState.pendingReauthAccountId
    if (reauthAccountId != null) {
        RouteLaunchState.pendingReauthAccountId = null
        RouteLaunchState.pendingOAuthProviderName = null
        RouteLaunchState.pendingOAuthReturnToCaller = false
        RouteLaunchState.pendingReauthCallback.value = reauthAccountId to callbackUrl
        controller.push(Route.SettingsAccountDetail(accountId = reauthAccountId))
        return
    }

    val returnToCaller = RouteLaunchState.pendingOAuthReturnToCaller
    RouteLaunchState.pendingOAuthReturnToCaller = false
    RouteLaunchState.pendingOAuthCallback.value = callbackUrl
    if (!controller.popTo { it is Route.AddAccountCredentials }) {
        val providerName =
            RouteLaunchState.pendingOAuthProviderName
                ?.takeIf { it.isNotBlank() }
                ?: EmailProvider.GOOGLE.name
        controller.push(
            Route.AddAccountCredentials(
                providerName = providerName,
                returnToCaller = returnToCaller,
            ),
        )
    }
}

internal fun Route.toDetailPaneTarget(): DetailPaneTarget? =
    when (this) {
        is Route.Thread -> {
            DetailPaneTarget.Thread(
                threadId = threadId,
                mailboxId = mailboxId,
                focusedEmailId = focusedEmailId,
            )
        }

        is Route.BurstDigest -> {
            DetailPaneTarget.Burst(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                bundleId = bundleId,
                streamLabel = streamLabel,
                windowStart = windowStart,
                windowEnd = windowEnd,
                category = Category.entries.firstOrNull { it.name == categoryName },
            )
        }

        else -> {
            null
        }
    }

internal fun resolveActiveMailboxDetailTarget(layout: TwoPaneStackLayout?): DetailPaneTarget? {
    val detailEntry = layout?.detailEntry ?: return null
    return if (layout.isDirectMailboxDetail) {
        detailEntry.route.toDetailPaneTarget()
    } else {
        (layout.rootDetailEntry?.route as? Route.BurstDigest)?.toDetailPaneTarget()
    }
}

internal fun clearDirectMailboxDetail(controller: PureMailBackStackController): Boolean {
    val layout = resolveTwoPaneStackLayout(controller.entries, isTwoPane = true)
    if (layout == null || !layout.isDirectMailboxDetail) return false
    return controller.clearDetailAboveMailbox(animate = false)
}

internal fun reconcileDirectMailboxDetailThread(
    controller: PureMailBackStackController,
    nextItem: ThreadQueueItem?,
): Boolean {
    val layout = resolveTwoPaneStackLayout(controller.entries, isTwoPane = true)
    if (layout == null || !layout.isDirectMailboxDetail || layout.detailEntry?.route !is Route.Thread) {
        return false
    }
    if (nextItem != null) {
        controller.openDetailAboveMailbox(
            detailRoute =
                Route.Thread(
                    threadId = nextItem.threadId,
                    mailboxId = nextItem.mailboxId,
                    focusedEmailId = nextItem.focusedEmailId,
                ),
            animate = false,
        )
        return true
    }
    return controller.clearDetailAboveMailbox(animate = false)
}

internal fun openDetailRoute(
    controller: PureMailBackStackController,
    detailRoute: Route,
    isTwoPane: Boolean,
) {
    controller.openDetailAboveMailbox(
        detailRoute = detailRoute,
        animate = !isTwoPane,
    )
}

internal fun openSearchResultThread(
    controller: PureMailBackStackController,
    threadRoute: Route.Thread,
) {
    controller.push(threadRoute)
}

internal fun buildDigestBundleId(
    accountId: String,
    streamKey: String,
    threadIds: List<String>,
): String {
    val scopePart = streamKey.ifBlank { accountId.ifBlank { "digest" } }
    val threadsPart = threadIds.take(6).joinToString(",")
    return "${MailRepository.NOTIFICATION_DIGEST_BUNDLE_PREFIX}$scopePart:$threadsPart"
}
