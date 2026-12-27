package top.xihale.puremail.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailDeliveryMode
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.push.NotificationHelper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationsSettingsCategoryRoutingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleAccount(
        id: String,
        email: String,
        displayName: String = "",
    ): Account =
        Account(
            id = id,
            email = email,
            displayName = displayName,
            username = email,
            color = 0xFF324D6AL,
            authentication = Authentication.PASSWORD,
            imap = ServerEndpoint(host = "imap.example.com", port = 993, security = Security.TLS),
            smtp = ServerEndpoint(host = "smtp.example.com", port = 465, security = Security.TLS),
        )

    private fun createRepoWithAccounts(
        scope: CoroutineScope,
        configs: List<AccountConfig>,
        settingsRepo: InMemorySettingsRepository = InMemorySettingsRepository(),
    ): Pair<MailRepository, List<Account>> {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settingsRepo,
                undoManager = UndoManager(scope),
                scope = scope,
            )
        val added =
            runBlocking {
                configs.map { config ->
                    repo.addAccount(
                        config = config,
                        secret = "secret",
                        refreshAfter = true,
                        syncPushRelay = false,
                    )
                }
            }
        return repo to added
    }

    private fun accountConfig(
        email: String,
        displayName: String,
    ): AccountConfig =
        AccountConfig(
            email = email,
            displayName = displayName,
            username = email,
            imap = ServerEndpoint(host = "imap.example.com", port = 993, security = Security.TLS),
            smtp = ServerEndpoint(host = "smtp.example.com", port = 465, security = Security.TLS),
        )

    @Test
    fun resolveCategoryChannelTapAction_routesByConnectedAccountCount() {
        val blank = sampleAccount(id = "   ", email = "blank@example.com")
        val work = sampleAccount(id = "acc-work", email = "work@acme.dev", displayName = "Work")
        val personal = sampleAccount(id = "acc-personal", email = "me@gmail.com", displayName = "Personal")

        assertEquals(CategoryChannelTapAction.OpenAppSettings, resolveCategoryChannelTapAction(emptyList()))
        assertEquals(CategoryChannelTapAction.OpenAppSettings, resolveCategoryChannelTapAction(listOf(blank)))
        assertEquals(
            CategoryChannelTapAction.OpenAccountChannel(work),
            resolveCategoryChannelTapAction(listOf(work)),
        )
        assertEquals(
            CategoryChannelTapAction.OpenAccountChannel(work),
            resolveCategoryChannelTapAction(listOf(blank, work)),
        )
        assertEquals(
            CategoryChannelTapAction.PickAccount,
            resolveCategoryChannelTapAction(listOf(work, personal)),
        )
    }

    private fun Context.findActivity(): Activity {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        error("Expected Activity context")
    }

    @Test
    fun categoryRowTap_withZeroAccounts_opensAppNotificationSettings() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, _) = createRepoWithAccounts(scope, emptyList())
            val settingsRepo = InMemorySettingsRepository()
            val viewModel = SettingsViewModel(repo, settingsRepo)
            lateinit var hostContext: Context

            composeRule.setContent {
                hostContext = LocalContext.current
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            composeRule
                .onNode(hasClickAction() and hasText("Primary", substring = true) and hasText("Tap to customize", substring = true))
                .performScrollTo()
                .assertIsEnabled()
                .assertHasClickAction()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            val activity = hostContext.findActivity()
            val startedIntent = shadowOf(activity).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent.action)
            assertEquals(activity.packageName, startedIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun categoryRowTap_withOneAccount_opensPerAccountChannelSettings() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, accounts) =
                createRepoWithAccounts(
                    scope,
                    listOf(accountConfig("work@acme.dev", "Work")),
                )
            val work = accounts.single()
            val settingsRepo = InMemorySettingsRepository()
            val viewModel = SettingsViewModel(repo, settingsRepo)
            lateinit var hostContext: Context

            composeRule.setContent {
                hostContext = LocalContext.current
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            composeRule
                .onNode(hasClickAction() and hasText("Primary", substring = true) and hasText("Tap to customize", substring = true))
                .performScrollTo()
                .assertIsEnabled()
                .assertHasClickAction()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            val startedIntent = shadowOf(hostContext.findActivity()).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, startedIntent.action)
            assertEquals(
                NotificationHelper.channelIdForAccountCategory(work.id, Category.PRIMARY),
                startedIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun categoryRowTap_withMultipleAccounts_opensAccountPickerAndRoutesToSelectedAccountChannel() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, accounts) =
                createRepoWithAccounts(
                    scope,
                    listOf(
                        accountConfig("work@acme.dev", "Work"),
                        accountConfig("personal@gmail.com", "Personal"),
                    ),
                )
            val personal = accounts[1]
            val settingsRepo = InMemorySettingsRepository()
            val viewModel = SettingsViewModel(repo, settingsRepo)
            lateinit var hostContext: Context

            composeRule.setContent {
                hostContext = LocalContext.current
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            composeRule
                .onNode(hasClickAction() and hasText("Transactions", substring = true) and hasText("Tap to customize", substring = true))
                .performScrollTo()
                .assertIsEnabled()
                .assertHasClickAction()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Choose account").assertIsDisplayed()
            composeRule.onNode(isSelectable() and hasText("Personal", substring = true)).performClick()
            composeRule.waitForIdle()

            val startedIntent = shadowOf(hostContext.findActivity()).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, startedIntent.action)
            assertEquals(
                NotificationHelper.channelIdForAccountCategory(personal.id, Category.TRANSACTIONS),
                startedIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun notificationsSettings_rendersFourSectionsDeduplicatedCategoriesAndNoProtocolJargon() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, _) =
                createRepoWithAccounts(
                    scope,
                    listOf(
                        accountConfig("work@acme.dev", "Work"),
                        accountConfig("personal@gmail.com", "Personal"),
                    ),
                )
            val settingsRepo = InMemorySettingsRepository()
            val viewModel = SettingsViewModel(repo, settingsRepo)

            composeRule.setContent {
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            // Four top-level sections
            composeRule.onNodeWithText("Delivery").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Categories & accounts").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Schedule & timing").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Alerts & rules").performScrollTo().assertIsDisplayed()

            // Categories appear once each even with multiple accounts connected
            composeRule.onAllNodesWithText("Primary").assertCountEquals(1)
            composeRule.onAllNodesWithText("Transactions").assertCountEquals(1)
            composeRule.onAllNodesWithText("Updates").assertCountEquals(1)
            composeRule.onAllNodesWithText("Promotions").assertCountEquals(1)

            // Secondary timing row hidden until Daily summary is enabled
            composeRule.onAllNodesWithText("Summary time").assertCountEquals(0)

            // No raw protocol jargon on the primary Notifications settings screen
            composeRule.onAllNodesWithText("IMAP IDLE", substring = true).assertCountEquals(0)
            composeRule.onAllNodesWithText("UnifiedPush", substring = true).assertCountEquals(0)
            composeRule.onAllNodesWithText("Direct Webhook", substring = true).assertCountEquals(0)
            composeRule.onAllNodesWithText("Burst coalescing window", substring = true).assertCountEquals(0)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mailDeliverySelector_updatesFlagsAtomicallyAndTogglesIntervalSlider() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val settingsRepo =
                InMemorySettingsRepository(
                    initial =
                        UserSettings(
                            notificationsEnabled = true,
                            backgroundSyncEnabled = true,
                            pushEnabled = false,
                        ),
                )
            val (repo, _) = createRepoWithAccounts(scope, emptyList(), settingsRepo)
            val viewModel = SettingsViewModel(repo, settingsRepo)

            composeRule.setContent {
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            // Default is Periodic with interval slider visible
            composeRule.onNode(isSelectable() and hasText("Periodic")).assertIsSelected()
            composeRule.onNodeWithText("Interval").performScrollTo().assertIsDisplayed()

            // Switch to Instant: clears backgroundSyncEnabled and hides interval slider
            composeRule
                .onNode(isSelectable() and hasText("Instant"))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertEquals(MailDeliveryMode.INSTANT, settingsRepo.settings.value.selectedMailDeliveryMode)
            assertTrue(settingsRepo.settings.value.pushEnabled)
            assertFalse(settingsRepo.settings.value.backgroundSyncEnabled)
            composeRule.onAllNodesWithText("Interval").assertCountEquals(0)

            // Switch to Manual: clears both pushEnabled and backgroundSyncEnabled
            composeRule
                .onNode(isSelectable() and hasText("Manual"))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertEquals(MailDeliveryMode.MANUAL, settingsRepo.settings.value.selectedMailDeliveryMode)
            assertFalse(settingsRepo.settings.value.pushEnabled)
            assertFalse(settingsRepo.settings.value.backgroundSyncEnabled)
            composeRule.onAllNodesWithText("Interval").assertCountEquals(0)

            // Switch back to Periodic: restores interval slider
            composeRule
                .onNode(isSelectable() and hasText("Periodic"))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            assertEquals(MailDeliveryMode.PERIODIC, settingsRepo.settings.value.selectedMailDeliveryMode)
            assertFalse(settingsRepo.settings.value.pushEnabled)
            assertTrue(settingsRepo.settings.value.backgroundSyncEnabled)
            composeRule.onNodeWithText("Interval").performScrollTo().assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun relayActiveState_showsInstantViaRelayLinkAndCollapsibleAdvancedDelivery() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, _) = createRepoWithAccounts(scope, emptyList())
            val settingsRepo =
                InMemorySettingsRepository(
                    initial =
                        UserSettings(
                            notificationsEnabled = true,
                            pushRelayEnabled = true,
                            pushRelayUrl = "https://relay.example.com",
                            unifiedPushEndpoint = "https://ntfy.example.com/topic",
                        ),
                )
            val viewModel = SettingsViewModel(repo, settingsRepo)
            var pushRelayClicks = 0
            var setupGuideClicks = 0

            composeRule.setContent {
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        onOpenPushRelay = { pushRelayClicks++ },
                        onOpenSetupGuide = { setupGuideClicks++ },
                        viewModel = viewModel,
                    )
                }
            }

            composeRule.onNodeWithText("Instant via relay").performScrollTo().assertIsDisplayed()
            composeRule
                .onNode(hasClickAction() and hasText("Instant via relay", substring = true))
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(1, pushRelayClicks)

            // Advanced delivery is collapsed by default
            composeRule.onAllNodesWithText("Setup guide").assertCountEquals(0)

            // Expanding Advanced delivery reveals Push relay & Setup guide
            composeRule
                .onNode(hasClickAction() and hasText("Advanced delivery", substring = true))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            composeRule
                .onNode(hasClickAction() and hasText("Setup guide", substring = true))
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(1, setupGuideClicks)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun compactAccountRow_opensChannelSettingsAndTogglesMute() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val (repo, accounts) =
                createRepoWithAccounts(
                    scope,
                    listOf(accountConfig("work@acme.dev", "Work")),
                )
            val work = accounts.single()
            val settingsRepo = InMemorySettingsRepository()
            val viewModel = SettingsViewModel(repo, settingsRepo)
            lateinit var hostContext: Context

            composeRule.setContent {
                hostContext = LocalContext.current
                MaterialTheme {
                    NotificationsSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settingsRepo,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }

            composeRule
                .onNodeWithContentDescription("System notification channel settings")
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            val startedIntent = shadowOf(hostContext.findActivity()).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, startedIntent.action)
            assertEquals(
                NotificationHelper.channelIdForAccountCategory(work.id, Category.PRIMARY),
                startedIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID),
            )
        } finally {
            scope.cancel()
        }
    }
}
