package top.xihale.puremail.navigation

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import top.xihale.puremail.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.AndroidKeystoreSecretStore
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.accounts.AddAccountScreen
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.attachment.AttachmentPreviewScreen
import top.xihale.puremail.feature.compose.ComposeInitialParams
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.compose.ComposeScreen
import top.xihale.puremail.feature.inbox.MailboxScreen
import top.xihale.puremail.feature.onboarding.OnboardingScreen
import top.xihale.puremail.feature.search.SearchScreen
import top.xihale.puremail.feature.settings.AboutSettingsScreen
import top.xihale.puremail.feature.settings.AccessibilitySettingsScreen
import top.xihale.puremail.feature.settings.AccountDetailSettingsScreen
import top.xihale.puremail.feature.settings.AccountsSettingsScreen
import top.xihale.puremail.feature.settings.AppearanceSettingsScreen
import top.xihale.puremail.feature.settings.BackupSettingsScreen
import top.xihale.puremail.feature.settings.IdentitySettingsScreen
import top.xihale.puremail.feature.settings.NotificationsSettingsScreen
import top.xihale.puremail.feature.settings.PushRelaySettingsScreen
import top.xihale.puremail.feature.settings.ReadingSettingsScreen
import top.xihale.puremail.feature.settings.SecuritySettingsScreen
import top.xihale.puremail.feature.settings.ServersSettingsScreen
import top.xihale.puremail.feature.settings.SettingsScreen
import top.xihale.puremail.feature.thread.MessageFileScreen
import top.xihale.puremail.feature.thread.ThreadScreen
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import kotlinx.serialization.Serializable

/**
 * Type-safe Jetpack Compose Navigation routes for OpenMailbox.
 */
sealed interface Route {
    @Serializable
    data object Onboarding : Route

    @Serializable
    data class AddAccount(
        val providerName: String = EmailProvider.GOOGLE.name,
    ) : Route

    @Serializable
    data object Mailbox : Route

    @Serializable
    data class Search(
        val mailboxId: String? = null,
    ) : Route

    @Serializable
    data class Thread(
        val threadId: String,
        val mailboxId: String,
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
    ) : Route

    @Serializable
    data class Compose(
        val mode: String = ComposeMode.NEW.name,
        val accountId: String? = null,
        val replyToEmailId: String? = null,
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
    data class SettingsAccountDetail(val accountId: String) : Route

    @Serializable
    data class SettingsIdentity(val accountId: String) : Route

    @Serializable
    data class SettingsServers(val accountId: String) : Route

    @Serializable
    data object SettingsAppearance : Route

    @Serializable
    data object SettingsReading : Route

    @Serializable
    data object SettingsNotifications : Route

    @Serializable
    data object SettingsPushRelay : Route

    @Serializable
    data object SettingsAccessibility : Route

    @Serializable
    data class SettingsBackup(
        val fromOnboarding: Boolean = false,
    ) : Route

    @Serializable
    data object SettingsSecurity : Route

    @Serializable
    data object SettingsAbout : Route
}

/**
 * External intent / deep-link actions forwarded from [top.xihale.puremail.MainActivity].
 */
sealed interface AppLaunchAction {
    data class OAuthCallback(val url: String) : AppLaunchAction
    data class OpenCompose(val params: ComposeInitialParams) : AppLaunchAction
    data class OpenThread(val threadId: String, val mailboxId: String) : AppLaunchAction
    data class OpenMessageFile(val filePath: String) : AppLaunchAction
    data class OpenSearch(val mailboxId: String? = null) : AppLaunchAction
    data object OpenInbox : AppLaunchAction
}

/**
 * Root Compose NavHost connecting Onboarding, AddAccount, Mailbox/Inbox, Search, Thread,
 * MessageFile, Attachment, Compose, and Settings + all 9 Settings sub-screens.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PureMailNavGraph(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    pendingAction: AppLaunchAction?,
    onActionConsumed: () -> Unit,
    modifier: Modifier = Modifier,
    secretStore: SecretStore? = null,
) {
    val appContext = LocalContext.current.applicationContext
    val resolvedSecretStore = remember(secretStore, appContext) {
        secretStore
            ?: (appContext as? PureMailApp)?.container?.secretStore
            ?: AndroidKeystoreSecretStore(appContext)
    }
    val isBooted by mailRepository.isBooted.collectAsStateWithLifecycle()

    if (!isBooted) {
        FullScreenExpressiveLoading(
            message = stringResource(R.string.common_starting_app),
            modifier = modifier,
        )
        return
    }

    val navController = rememberNavController()
    val startDestination: Route = remember {
        if (mailRepository.accounts.value.isEmpty()) Route.Onboarding else Route.Mailbox
    }
    val reduceMotion = LocalReduceMotion.current
    val motionScheme = MaterialTheme.motionScheme

    var pendingOAuthCallback by remember { mutableStateOf<String?>(null) }
    var pendingReauthAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingReauthCallback by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingComposePrefill by remember { mutableStateOf<ComposeInitialParams?>(null) }

    LaunchedEffect(pendingAction) {
        when (val action = pendingAction) {
            null -> Unit
            is AppLaunchAction.OAuthCallback -> {
                val reauthAccountId = pendingReauthAccountId
                if (reauthAccountId != null) {
                    pendingReauthAccountId = null
                    pendingReauthCallback = reauthAccountId to action.url
                    navController.navigate(Route.SettingsAccountDetail(accountId = reauthAccountId)) {
                        launchSingleTop = true
                    }
                } else {
                    pendingOAuthCallback = action.url
                    // Ensure AddAccountScreen is visible if not already on it
                    navController.navigate(Route.AddAccount()) {
                        launchSingleTop = true
                    }
                }
                onActionConsumed()
            }
            is AppLaunchAction.OpenCompose -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    pendingComposePrefill = action.params
                    navController.navigate(
                        Route.Compose(
                            mode = action.params.mode.name,
                            accountId = action.params.accountId,
                            replyToEmailId = action.params.replyToEmailId,
                            threadId = action.params.threadId,
                            mailboxId = action.params.mailboxId,
                            mailtoUri = action.params.mailtoUri,
                            prefillSubject = action.params.prefillSubject,
                            prefillBody = action.params.prefillBody,
                        ),
                    ) {
                        launchSingleTop = true
                    }
                }
                onActionConsumed()
            }
            is AppLaunchAction.OpenThread -> {
                navController.navigate(
                    Route.Thread(threadId = action.threadId, mailboxId = action.mailboxId),
                ) {
                    launchSingleTop = true
                }
                onActionConsumed()
            }
            is AppLaunchAction.OpenMessageFile -> {
                navController.navigate(Route.MessageFile(filePath = action.filePath)) {
                    launchSingleTop = true
                }
                onActionConsumed()
            }
            is AppLaunchAction.OpenSearch -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    navController.navigate(Route.Search(mailboxId = action.mailboxId)) {
                        launchSingleTop = true
                    }
                }
                onActionConsumed()
            }
            AppLaunchAction.OpenInbox -> {
                if (mailRepository.accounts.value.isNotEmpty()) {
                    navController.navigate(Route.Mailbox) {
                        popUpTo(navController.graph.startDestinationId) {
                            inclusive = false
                        }
                        launchSingleTop = true
                    }
                }
                onActionConsumed()
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = { NavTransitions.sharedAxisXEnter(reduceMotion, motionScheme) },
        exitTransition = { NavTransitions.sharedAxisXExit(reduceMotion, motionScheme) },
        popEnterTransition = { NavTransitions.sharedAxisXPopEnter(reduceMotion, motionScheme) },
        popExitTransition = { NavTransitions.sharedAxisXPopExit(reduceMotion, motionScheme) },
        modifier = modifier,
    ) {
        composable<Route.Onboarding> {
            OnboardingScreen(
                onSelectProvider = { provider ->
                    navController.navigate(Route.AddAccount(provider.name))
                },
                onImportBackup = {
                    navController.navigate(Route.SettingsBackup(fromOnboarding = true))
                },
            )
        }

        composable<Route.AddAccount> { entry ->
            val route = entry.toRoute<Route.AddAccount>()
            val initialProvider = runCatching { EmailProvider.valueOf(route.providerName) }
                .getOrDefault(EmailProvider.GOOGLE)
            LaunchedEffect(Unit) {
                pendingReauthAccountId = null
            }
            AddAccountScreen(
                mailRepository = mailRepository,
                initialProvider = initialProvider,
                oauthCallbackUrl = pendingOAuthCallback,
                onOAuthCallbackConsumed = { pendingOAuthCallback = null },
                onNavigateBack = { navController.popBackStack() },
                onAccountAdded = {
                    navController.navigate(Route.Mailbox) {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }

        composable<Route.Mailbox>(
            exitTransition = {
                when {
                    targetState.destination.hasRoute<Route.Search>() ->
                        NavTransitions.fadeThroughExit(reduceMotion, motionScheme)
                    targetState.destination.hasRoute<Route.Compose>() ->
                        NavTransitions.modalRiseBackgroundExit(reduceMotion, motionScheme)
                    else -> NavTransitions.sharedAxisXExit(reduceMotion, motionScheme)
                }
            },
            popEnterTransition = {
                when {
                    initialState.destination.hasRoute<Route.Search>() ->
                        NavTransitions.fadeThroughPopEnter(reduceMotion, motionScheme)
                    initialState.destination.hasRoute<Route.Compose>() ->
                        NavTransitions.modalRiseBackgroundPopEnter(reduceMotion, motionScheme)
                    else -> NavTransitions.sharedAxisXPopEnter(reduceMotion, motionScheme)
                }
            },
        ) {
            MailboxScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onOpenThread = { threadId, mailboxId ->
                    navController.navigate(Route.Thread(threadId = threadId, mailboxId = mailboxId))
                },
                onOpenSearch = { mailboxId ->
                    navController.navigate(Route.Search(mailboxId = mailboxId))
                },
                onOpenCompose = { accountId ->
                    pendingComposePrefill = null
                    navController.navigate(Route.Compose(accountId = accountId))
                },
                onAddAccount = {
                    navController.navigate(Route.AddAccount(EmailProvider.GOOGLE.name))
                },
                onReconnectAccount = { accountId ->
                    navController.navigate(Route.SettingsAccountDetail(accountId = accountId))
                },
                onOpenSettings = {
                    navController.navigate(Route.Settings)
                },
            )
        }

        composable<Route.Search>(
            enterTransition = { NavTransitions.fadeThroughEnter(reduceMotion, motionScheme) },
            exitTransition = {
                if (targetState.destination.hasRoute<Route.Thread>()) {
                    NavTransitions.sharedAxisXExit(reduceMotion, motionScheme)
                } else {
                    NavTransitions.fadeThroughExit(reduceMotion, motionScheme)
                }
            },
            popEnterTransition = {
                if (initialState.destination.hasRoute<Route.Thread>()) {
                    NavTransitions.sharedAxisXPopEnter(reduceMotion, motionScheme)
                } else {
                    NavTransitions.fadeThroughPopEnter(reduceMotion, motionScheme)
                }
            },
            popExitTransition = { NavTransitions.fadeThroughPopExit(reduceMotion, motionScheme) },
        ) { entry ->
            val route = entry.toRoute<Route.Search>()
            SearchScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                initialMailboxId = route.mailboxId,
                onBack = { navController.popBackStack() },
                onOpenThread = { threadId, mailboxId ->
                    navController.navigate(Route.Thread(threadId = threadId, mailboxId = mailboxId))
                },
            )
        }

        composable<Route.Thread>(
            exitTransition = {
                if (targetState.destination.hasRoute<Route.Compose>()) {
                    NavTransitions.modalRiseBackgroundExit(reduceMotion, motionScheme)
                } else {
                    NavTransitions.sharedAxisXExit(reduceMotion, motionScheme)
                }
            },
            popEnterTransition = {
                if (initialState.destination.hasRoute<Route.Compose>()) {
                    NavTransitions.modalRiseBackgroundPopEnter(reduceMotion, motionScheme)
                } else {
                    NavTransitions.sharedAxisXPopEnter(reduceMotion, motionScheme)
                }
            },
        ) { entry ->
            val route = entry.toRoute<Route.Thread>()
            ThreadScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                threadId = route.threadId,
                mailboxId = route.mailboxId,
                onBack = { navController.popBackStack() },
                onReply = { emailId, replyAll ->
                    pendingComposePrefill = null
                    navController.navigate(
                        Route.Compose(
                            mode = if (replyAll) ComposeMode.REPLY_ALL.name else ComposeMode.REPLY.name,
                            replyToEmailId = emailId,
                            threadId = route.threadId,
                            mailboxId = route.mailboxId,
                        ),
                    )
                },
                onForward = { emailId ->
                    pendingComposePrefill = null
                    navController.navigate(
                        Route.Compose(
                            mode = ComposeMode.FORWARD.name,
                            replyToEmailId = emailId,
                            threadId = route.threadId,
                            mailboxId = route.mailboxId,
                        ),
                    )
                },
                onOpenAttachment = { emailId, attachment ->
                    navController.navigate(
                        Route.Attachment(
                            emailId = emailId,
                            attachmentIndex = attachment.index,
                            filename = attachment.filename,
                            mimeType = attachment.mimeType,
                            sizeBytes = attachment.size,
                        ),
                    )
                },
            )
        }

        composable<Route.MessageFile> { entry ->
            val route = entry.toRoute<Route.MessageFile>()
            MessageFileScreen(
                mailRepository = mailRepository,
                filePath = route.filePath,
                onBack = { navController.popBackStack() },
                onOpenAttachment = { emlPath, attachment ->
                    navController.navigate(
                        Route.Attachment(
                            emailId = null,
                            attachmentIndex = attachment.index,
                            filename = attachment.filename,
                            mimeType = attachment.mimeType,
                            sizeBytes = attachment.size,
                            emlFilePath = emlPath,
                        ),
                    )
                },
            )
        }

        composable<Route.Attachment> { entry ->
            val route = entry.toRoute<Route.Attachment>()
            AttachmentPreviewScreen(
                mailRepository = mailRepository,
                emailId = route.emailId,
                attachmentIndex = route.attachmentIndex,
                filename = route.filename,
                mimeType = route.mimeType,
                sizeBytes = route.sizeBytes,
                emlFilePath = route.emlFilePath,
                onBack = { navController.popBackStack() },
            )
        }

        composable<Route.Compose>(
            enterTransition = { NavTransitions.modalRiseEnter(reduceMotion, motionScheme) },
            exitTransition = { NavTransitions.modalRisePopExit(reduceMotion, motionScheme) },
            popEnterTransition = { NavTransitions.modalRiseEnter(reduceMotion, motionScheme) },
            popExitTransition = { NavTransitions.modalRisePopExit(reduceMotion, motionScheme) },
        ) { entry ->
            val route = entry.toRoute<Route.Compose>()
            val mode = runCatching { ComposeMode.valueOf(route.mode) }.getOrDefault(ComposeMode.NEW)
            val richPrefill = remember(route) {
                val captured = pendingComposePrefill
                pendingComposePrefill = null
                captured
            }
            val initialParams = richPrefill ?: ComposeInitialParams(
                mode = mode,
                accountId = route.accountId,
                replyToEmailId = route.replyToEmailId,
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
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.Settings> {
            SettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
                onOpenAccounts = { navController.navigate(Route.SettingsAccounts) },
                onOpenAppearance = { navController.navigate(Route.SettingsAppearance) },
                onOpenReading = { navController.navigate(Route.SettingsReading) },
                onOpenNotifications = { navController.navigate(Route.SettingsNotifications) },
                onOpenPushRelay = { navController.navigate(Route.SettingsPushRelay) },
                onOpenAccessibility = { navController.navigate(Route.SettingsAccessibility) },
                onOpenBackup = { navController.navigate(Route.SettingsBackup()) },
                onOpenSecurity = { navController.navigate(Route.SettingsSecurity) },
                onOpenAbout = { navController.navigate(Route.SettingsAbout) },
            )
        }

        composable<Route.SettingsAccounts> {
            AccountsSettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
                onOpenAccountDetail = { accountId ->
                    navController.navigate(Route.SettingsAccountDetail(accountId = accountId))
                },
                onAddAccount = {
                    navController.navigate(Route.AddAccount(EmailProvider.GOOGLE.name))
                },
            )
        }

        composable<Route.SettingsAccountDetail> { entry ->
            val route = entry.toRoute<Route.SettingsAccountDetail>()
            val matchingReauthUrl = pendingReauthCallback
                ?.takeIf { it.first == route.accountId }
                ?.second
            AccountDetailSettingsScreen(
                accountId = route.accountId,
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
                onOpenIdentity = { id -> navController.navigate(Route.SettingsIdentity(id)) },
                onOpenServers = { id -> navController.navigate(Route.SettingsServers(id)) },
                reauthCallbackUrl = matchingReauthUrl,
                onReauthStarted = { id -> pendingReauthAccountId = id },
                onReauthCallbackConsumed = { pendingReauthCallback = null },
            )
        }

        composable<Route.SettingsIdentity> { entry ->
            val route = entry.toRoute<Route.SettingsIdentity>()
            IdentitySettingsScreen(
                accountId = route.accountId,
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsServers> { entry ->
            val route = entry.toRoute<Route.SettingsServers>()
            ServersSettingsScreen(
                accountId = route.accountId,
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsAppearance> {
            AppearanceSettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsReading> {
            ReadingSettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsNotifications> {
            NotificationsSettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
                onOpenPushRelay = { navController.navigate(Route.SettingsPushRelay) },
            )
        }

        composable<Route.SettingsPushRelay> {
            PushRelaySettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                secretStore = resolvedSecretStore,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsAccessibility> {
            AccessibilitySettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsBackup> { entry ->
            val route = entry.toRoute<Route.SettingsBackup>()
            BackupSettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                secretStore = resolvedSecretStore,
                fromOnboarding = route.fromOnboarding,
                onNavigateBack = { navController.popBackStack() },
                onOpenAddAccount = { provider ->
                    navController.navigate(Route.AddAccount(provider.name))
                },
                onRestoreCompletedWithAccounts = if (route.fromOnboarding) {
                    {
                        navController.navigate(Route.Mailbox) {
                            popUpTo(0) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                } else {
                    null
                },
            )
        }

        composable<Route.SettingsSecurity> {
            SecuritySettingsScreen(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<Route.SettingsAbout> {
            AboutSettingsScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}
