package top.xihale.puremail.feature.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.compose.ComposeUiState
import top.xihale.puremail.feature.compose.formatSendConfirmationMessage

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsConfirmDialogsAndFeedbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        appScope.cancel()
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationsSettings_cadenceDeleteRequiresConfirmationAndShowsFeedback() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            repo.boot()
            repo.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "digest@example.com",
                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
            )
        }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                NotificationsSettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val resetCd = context.getString(R.string.settings_notifications_cadence_reset)
        val dialogTitle = context.getString(R.string.settings_notifications_cadence_delete_dialog_title)
        val cancelLabel = context.getString(R.string.common_cancel)
        val deletedFeedback = context.getString(R.string.settings_notifications_cadence_deleted)

        composeRule.onNodeWithContentDescription(resetCd).performScrollTo().performClick()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()

        // Cancel makes no change
        composeRule.onNodeWithText(cancelLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(1, repo.streamRules.value.size)

        // Confirm deletes rule and shows localized confirmation snackbar
        composeRule.onNodeWithContentDescription(resetCd).performScrollTo().performClick()
        composeRule.onNodeWithText(resetCd).performClick()
        composeRule.waitForIdle()

        assertTrue(repo.streamRules.value.isEmpty())
        composeRule.onNodeWithText(deletedFeedback).assertIsDisplayed()
    }

    @Test
    fun readingSettings_clearTrustedImageSendersRequiresConfirmationAndShowsFeedback() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        runBlocking {
            settings.allowRemoteImageSender("news@example.com")
            settings.allowRemoteImageSender("updates@example.com")
        }
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { repo.boot() }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                ReadingSettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val trustedSendersTitle = context.getString(R.string.settings_reading_trusted_image_senders_title)
        val clearAllLabel = context.getString(R.string.settings_reading_trusted_image_senders_clear_all)
        val dialogTitle = context.getString(R.string.settings_reading_trusted_image_senders_clear_dialog_title)
        val cancelLabel = context.getString(R.string.common_cancel)
        val clearedFeedback = context.getString(R.string.settings_status_trusted_image_senders_cleared)

        composeRule
            .onNodeWithText(trustedSendersTitle)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(clearAllLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()

        // Cancel preserves trusted senders
        composeRule.onNodeWithText(cancelLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(2, settings.settings.value.allowedRemoteImageSenders.size)

        // Confirm clears trusted senders and shows confirmation snackbar
        composeRule.onNodeWithText(clearAllLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(clearAllLabel)[1].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue(
            settings.settings.value.allowedRemoteImageSenders
                .isEmpty(),
        )
        composeRule.onNodeWithText(clearedFeedback).assertIsDisplayed()
    }

    @Test
    fun identitySettings_aliasDeleteRequiresConfirmationAndShowsFeedback() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        runBlocking {
            settings.setIdentities(
                "acc-1",
                listOf(AccountIdentity(id = "alias-1", name = "Support", email = "support@example.com")),
            )
        }
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { repo.boot() }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                IdentitySettingsScreen(
                    accountId = "acc-1",
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val removeCd = context.getString(R.string.account_remove_alias_cd)
        val dialogTitle = context.getString(R.string.account_remove_alias_dialog_title)
        val confirmLabel = context.getString(R.string.account_remove_confirm)
        val cancelLabel = context.getString(R.string.common_cancel)
        val removedFeedback = context.getString(R.string.settings_status_alias_removed)
        val aliasPill = context.getString(R.string.account_identity_pill_format, "Support", "support@example.com")

        // Select the non-primary alias so its remove action becomes visible
        composeRule.onNodeWithText(aliasPill).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(removeCd).performScrollTo().performClick()
        composeRule.onNodeWithText(dialogTitle).assertIsDisplayed()

        // Cancel leaves alias intact
        composeRule.onNodeWithText(cancelLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(
            1,
            settings.settings.value.identities["acc-1"]
                ?.size,
        )

        // Confirm removes alias and displays localized snackbar
        composeRule.onNodeWithText(removeCd).performScrollTo().performClick()
        composeRule.onNodeWithText(confirmLabel).performClick()
        composeRule.waitForIdle()

        assertTrue(
            settings.settings.value.identities["acc-1"]
                .isNullOrEmpty(),
        )
        composeRule.onNodeWithText(removedFeedback).assertIsDisplayed()
    }

    @Test
    fun blockedSenders_showsMappedErrorOnUnblockFailureAndUndoOnSuccess() {
        val baseGateway = FakeMailCoreGateway(seedSampleData = true)
        var failDelete = true
        val gateway =
            object : MailCoreGateway by baseGateway {
                override suspend fun deleteStreamRule(ruleId: String): Boolean {
                    if (failDelete) {
                        throw MailCoreException.Storage("raw sqlite failure")
                    }
                    return baseGateway.deleteStreamRule(ruleId)
                }
            }
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            repo.boot()
            repo.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "spam@example.com",
                deliveryMode = DeliveryMode.BLOCK,
            )
        }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                BlockedSendersScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val unblockLabel = context.getString(R.string.blocked_senders_action_unblock)
        val storageError = context.getString(R.string.error_storage)
        val undoMessage = context.getString(R.string.spam_undo_unblocked_sender, "spam@example.com")

        // Failing unblock renders mapped localized error snackbar
        composeRule.onNodeWithText(unblockLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(storageError).assertIsDisplayed()

        // Let the short error snackbar expire before verifying the undo snackbar
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()

        // Successful unblock still renders undo snackbar
        failDelete = false
        composeRule.onNodeWithText(unblockLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(undoMessage).assertIsDisplayed()
    }

    @Test
    fun notificationsSettings_hidesDigestTimeWhenOffAndAutoEnablesFromDeliveryModePicker() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            repo.boot()
            repo.setStreamRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "news@example.com",
                deliveryMode = DeliveryMode.BURST_COALESCED,
            )
        }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                NotificationsSettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val digestTimeTitle = context.getString(R.string.settings_notifications_digest_time_title)
        val digestModeLabel = context.getString(R.string.cadence_mode_digest_title)
        val expectedFeedback = context.getString(R.string.cadence_digest_auto_enabled, "08:00")

        // Digest delivery time row is hidden while master digest switch is off by default.
        assertFalse(settings.settings.value.notificationDigestEnabled)
        composeRule.onNodeWithText(digestTimeTitle).assertDoesNotExist()

        // Selecting SCHEDULED_DIGEST from DeliveryModePickerDialog auto-enables digest, shows time feedback, and reveals the row.
        composeRule.onNodeWithText("news@example.com", substring = true).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(digestModeLabel).performClick()
        composeRule.waitForIdle()

        assertTrue(settings.settings.value.notificationDigestEnabled)
        composeRule.onNodeWithText(expectedFeedback).assertIsDisplayed()
        composeRule.onNodeWithText(digestTimeTitle).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun templatesSettings_showsLocalizedErrorWhenDeleteFails() {
        val baseGateway = FakeMailCoreGateway(seedSampleData = true)
        var failDelete = true
        val gateway =
            object : MailCoreGateway by baseGateway {
                override suspend fun deleteTemplate(id: String): Boolean {
                    if (failDelete) {
                        throw MailCoreException.Storage("raw sqlite failure")
                    }
                    return baseGateway.deleteTemplate(id)
                }
            }
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            repo.boot()
            repo.createTemplate(
                title = "Follow-up",
                subject = "Checking in",
                body = "Hi there",
                accountId = null,
            )
        }

        composeRule.setContent {
            MaterialTheme {
                TemplatesSettingsScreen(
                    mailRepository = repo,
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val deleteAction = context.getString(R.string.templates_delete_action)
        val storageError = context.getString(R.string.error_storage)
        val deletedToast = context.getString(R.string.templates_deleted_toast)

        // Open delete confirmation dialog and confirm while deleteTemplate fails.
        composeRule.onNodeWithContentDescription(deleteAction).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(deleteAction).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(storageError).assertIsDisplayed()
        composeRule.onNodeWithText("raw sqlite failure", substring = true).assertDoesNotExist()
        assertEquals(1, repo.templates.value.size)

        // Let the short error snackbar expire, then verify successful deletion still shows confirmation.
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()

        failDelete = false
        composeRule.onNodeWithContentDescription(deleteAction).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(deleteAction).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(deletedToast).assertIsDisplayed()
        assertTrue(repo.templates.value.isEmpty())
    }

    @Test
    fun composeSettings_confirmBeforeSendingSubtitleClarifiesActiveUndoSendDelay() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { repo.boot() }
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                ComposeSettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val delayLabel = context.resources.getQuantityString(R.plurals.settings_undo_send_seconds, 5, 5)
        val subtitleWithUndo =
            context.getString(R.string.settings_reading_confirm_send_subtitle_with_undo, delayLabel)
        val subtitlePlain = context.getString(R.string.settings_reading_confirm_send_subtitle)

        composeRule.onNodeWithText(subtitleWithUndo).performScrollTo().assertIsDisplayed()

        runBlocking { settings.setUndoSendDelaySeconds(0) }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(subtitlePlain).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(subtitleWithUndo).assertDoesNotExist()
    }

    @Test
    fun composeSendConfirmationMessage_formatsRecipientsSubjectAndRegularAttachments() {
        val fullState =
            ComposeUiState(
                to =
                    listOf(
                        Address("Alice", "alice@example.com"),
                        Address("Bob", "bob@example.com"),
                        Address("Carol", "carol@example.com"),
                    ),
                cc = listOf(Address("Dave", "dave@example.com")),
                bcc =
                    listOf(
                        Address("Eve", "eve@example.com"),
                        Address("Frank", "frank@example.com"),
                    ),
                subject = "Quarterly Update",
                attachments =
                    listOf(
                        OutgoingAttachment(
                            filename = "report.pdf",
                            mimeType = "application/pdf",
                            path = "/tmp/report.pdf",
                            isInline = false,
                        ),
                        OutgoingAttachment(
                            filename = "inline.png",
                            mimeType = "image/png",
                            path = "/tmp/inline.png",
                            isInline = true,
                        ),
                    ),
            )
        val formattedFull = formatSendConfirmationMessage(fullState, context.resources)
        assertTrue(formattedFull.contains("alice@example.com, bob@example.com"))
        assertTrue(formattedFull.contains("+1 more"))
        assertTrue(formattedFull.contains("Cc: 1 recipient"))
        assertTrue(formattedFull.contains("Bcc: 2 recipients"))
        assertTrue(formattedFull.contains("Subject: Quarterly Update"))
        assertTrue(formattedFull.contains("Attachments: 1 file"))

        val minimalState =
            ComposeUiState(
                to = listOf(Address(null, "solo@example.com")),
                subject = "   ",
            )
        val formattedMinimal = formatSendConfirmationMessage(minimalState, context.resources)
        assertTrue(formattedMinimal.contains("To: solo@example.com"))
        assertTrue(formattedMinimal.contains(context.getString(R.string.no_subject)))
        assertFalse(formattedMinimal.contains("Cc:"))
        assertFalse(formattedMinimal.contains("Bcc:"))
        assertFalse(formattedMinimal.contains("Attachments:"))
    }
}
