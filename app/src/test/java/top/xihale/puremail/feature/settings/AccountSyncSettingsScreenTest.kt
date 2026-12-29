package top.xihale.puremail.feature.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.util.sortCustomFoldersForTree

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AccountSyncSettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var repoScope: CoroutineScope
    private lateinit var gateway: FakeMailCoreGateway
    private lateinit var settingsRepository: InMemorySettingsRepository
    private lateinit var mailRepository: MailRepository
    private lateinit var viewModel: SettingsViewModel
    private lateinit var customFolderId: String

    private fun resString(
        resId: Int,
        vararg args: Any,
    ): String = ApplicationProvider.getApplicationContext<Context>().getString(resId, *args)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repoScope = CoroutineScope(SupervisorJob() + testDispatcher)
        gateway = FakeMailCoreGateway()
        runBlocking {
            customFolderId = gateway.createMailbox("acc-1", "Finance").id
        }
        settingsRepository = InMemorySettingsRepository()
        mailRepository =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settingsRepository,
                undoManager = UndoManager(repoScope),
                scope = repoScope,
                ioDispatcher = testDispatcher,
            )
        runBlocking {
            mailRepository.refreshAccountsAndMailboxes(unlockSecrets = false)
        }
        viewModel = SettingsViewModel(mailRepository, settingsRepository)
    }

    @After
    fun tearDown() {
        repoScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun syncPeriodSheet_updatesAccountSyncWindow_includingAllMail() {
        composeRule.setContent {
            MaterialTheme {
                AccountSyncSettingsScreen(
                    accountId = "acc-1",
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        // Retention helper caption is visible beneath the sync history card.
        composeRule.onNodeWithText(resString(R.string.account_sync_period_retention_note)).assertIsDisplayed()

        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_summary_days, 30))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_90_days))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        assertEquals(
            90,
            mailRepository.accounts.value
                .first { it.id == "acc-1" }
                .syncWindowDays,
        )
        // Confirmation snackbar is emitted via SettingsFeedbackHost.
        composeRule.onNodeWithText(resString(R.string.account_sync_period_updated)).assertIsDisplayed()

        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_summary_days, 90))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_all))
            .performScrollTo()
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        // Selecting All mail opens ConfirmDialog without immediately changing syncWindowDays.
        composeRule.onNodeWithText(resString(R.string.account_sync_all_confirm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.account_sync_all_confirm_message)).assertIsDisplayed()
        assertEquals(
            90,
            mailRepository.accounts.value
                .first { it.id == "acc-1" }
                .syncWindowDays,
        )

        // Dismissing keeps the previous sync window.
        composeRule
            .onNodeWithText(resString(R.string.common_cancel))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(
            90,
            mailRepository.accounts.value
                .first { it.id == "acc-1" }
                .syncWindowDays,
        )

        // Re-open, select All mail, and explicitly confirm.
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_summary_days, 90))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_all))
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_all_confirm_action))
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        assertEquals(
            0,
            mailRepository.accounts.value
                .first { it.id == "acc-1" }
                .syncWindowDays,
        )
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_summary_all))
            .assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h470dp-xxhdpi")
    fun syncPeriodSheet_scrollsToReachAllPresetsOnCompactScreenWithLargeFont() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MaterialTheme {
                    AccountSyncSettingsScreen(
                        accountId = "acc-1",
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_summary_days, 30))
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_1_day))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_all))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun syncPeriodRow_showsSyncingStatusWhenAccountIsSyncing() {
        runBlocking {
            mailRepository.boot()
        }
        gateway.emitEvent(CoreEvent.SyncState("acc-1", SyncStatus.Syncing))

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true) {
                MaterialTheme {
                    AccountSyncSettingsScreen(
                        accountId = "acc-1",
                        mailRepository = mailRepository,
                        settingsRepository = settingsRepository,
                        onNavigateBack = {},
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val expectedSummary = resString(R.string.account_sync_period_summary_days, 30)
        composeRule
            .onNodeWithText(resString(R.string.account_sync_period_syncing, expectedSummary))
            .assertIsDisplayed()
    }

    @Test
    fun inboxIsLocked_andCustomFolderControlsEnforceSyncBeforeAlerts() {
        composeRule.setContent {
            MaterialTheme {
                AccountSyncSettingsScreen(
                    accountId = "acc-1",
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()

        // Inbox shows localized display name, locked status, and lock icon.
        composeRule.onNodeWithText(resString(R.string.mailbox_role_inbox)).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.account_sync_folder_inbox_status)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resString(R.string.account_sync_folder_inbox_locked)).assertIsDisplayed()

        // Custom folder starts with background sync off and alerts disabled.
        val syncSwitch =
            composeRule.onNodeWithContentDescription(
                resString(R.string.account_sync_folder_toggle_sync_cd, "Finance"),
            )
        syncSwitch.assertIsOff()
        composeRule
            .onNodeWithContentDescription(resString(R.string.account_sync_folder_alerts_disabled_cd, "Finance"))
            .assertIsNotEnabled()
        composeRule.onNodeWithText(resString(R.string.account_sync_folder_status_on_open)).assertIsDisplayed()

        // Enable background sync -> alerts button becomes enabled and muted.
        syncSwitch.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        syncSwitch.assertIsOn()
        val alertsButton =
            composeRule.onNodeWithContentDescription(
                resString(R.string.account_sync_folder_toggle_alerts_cd, "Finance"),
            )
        alertsButton.assertIsEnabled()
        alertsButton.assertWidthIsAtLeast(48.dp)
        alertsButton.assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(resString(R.string.account_sync_folder_status_sync_muted)).assertIsDisplayed()

        // Enable alerts -> both sync and alerts are on.
        alertsButton.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val afterAlertsOn = mailRepository.mailboxes.value.first { it.id == customFolderId }
        assertTrue(afterAlertsOn.syncInBackground)
        assertTrue(afterAlertsOn.notifyNewMail)
        composeRule.onNodeWithText(resString(R.string.account_sync_folder_status_sync_alerts)).assertIsDisplayed()

        // Disable background sync -> alerts automatically turn off and lock.
        syncSwitch.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val afterSyncOff = mailRepository.mailboxes.value.first { it.id == customFolderId }
        assertFalse(afterSyncOff.syncInBackground)
        assertFalse(afterSyncOff.notifyNewMail)
        composeRule
            .onNodeWithContentDescription(resString(R.string.account_sync_folder_alerts_disabled_cd, "Finance"))
            .assertIsNotEnabled()
    }

    @Test
    fun inboxShowsMutedStatus_whenAccountIsSilenced() {
        runBlocking {
            settingsRepository.setAccountSilenced("acc-1", true)
        }

        composeRule.setContent {
            MaterialTheme {
                AccountSyncSettingsScreen(
                    accountId = "acc-1",
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(resString(R.string.mailbox_role_inbox)).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.account_sync_folder_inbox_status_muted)).assertIsDisplayed()
    }

    @Test
    fun nestedCustomFolders_renderInTreeOrderWithIndentationAnd48dpAlertButtons() {
        runBlocking {
            gateway.createMailbox("acc-1", "Travel")
            val receipts = gateway.createMailbox("acc-1", "Receipts", parentMailboxId = customFolderId)
            gateway.createMailbox("acc-1", "Q4", parentMailboxId = receipts.id)
            mailRepository.refreshAccountsAndMailboxes(unlockSecrets = false)
        }

        val sortedNames =
            sortCustomFoldersForTree(
                mailRepository.mailboxes.value.filter { it.accountId == "acc-1" && it.role == null },
            ).map { it.name }
        assertEquals(listOf("Finance", "Receipts", "Q4", "Travel"), sortedNames)

        composeRule.setContent {
            MaterialTheme {
                AccountSyncSettingsScreen(
                    accountId = "acc-1",
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        val financeBounds = composeRule.onNodeWithText("Finance").getUnclippedBoundsInRoot()
        val receiptsBounds = composeRule.onNodeWithText("Receipts").getUnclippedBoundsInRoot()
        val q4Bounds = composeRule.onNodeWithText("Q4").getUnclippedBoundsInRoot()
        val travelBounds = composeRule.onNodeWithText("Travel").getUnclippedBoundsInRoot()

        // Tree vertical order: Finance -> Receipts -> Q4 -> Travel.
        assertTrue(financeBounds.top < receiptsBounds.top)
        assertTrue(receiptsBounds.top < q4Bounds.top)
        assertTrue(q4Bounds.top < travelBounds.top)

        // Nested folders are visibly indented relative to their parent.
        assertTrue(receiptsBounds.left > financeBounds.left)
        assertTrue(q4Bounds.left > receiptsBounds.left)

        // Alert bell buttons meet the 48.dp minimum touch target.
        val receiptsBell =
            composeRule.onNodeWithContentDescription(
                resString(R.string.account_sync_folder_alerts_disabled_cd, "Receipts"),
            )
        receiptsBell.assertWidthIsAtLeast(48.dp)
        receiptsBell.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun unknownAccountId_showsUnavailableFallbackCardAndNavigatesBack() {
        var navigatedBack = false

        composeRule.setContent {
            MaterialTheme {
                AccountSyncSettingsScreen(
                    accountId = "missing-account",
                    mailRepository = mailRepository,
                    settingsRepository = settingsRepository,
                    onNavigateBack = { navigatedBack = true },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(resString(R.string.account_sync_account_unavailable_title)).assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.account_sync_account_unavailable_message)).assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.account_sync_account_unavailable_action))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitForIdle()
        assertTrue(navigatedBack)
    }
}
