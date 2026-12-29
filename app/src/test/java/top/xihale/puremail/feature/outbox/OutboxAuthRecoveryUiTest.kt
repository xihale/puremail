package top.xihale.puremail.feature.outbox

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OutboxAuthRecoveryUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        appScope.cancel()
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun failedOutboxMessage(
        id: String,
        accountId: String,
        subject: String,
        lastError: String,
    ): OutboxMessage =
        OutboxMessage(
            id = id,
            accountId = accountId,
            recipients = listOf("alex@acme.io"),
            subject = subject,
            createdAt = 1_700_000_000_000L,
            attempts = 1,
            inFlight = false,
            lastError = lastError,
            status = OutboxStatus.FAILED,
        )

    @Test
    fun outboxMessageCard_authFailureShowsReconnectInsteadOfRetryAndKeepsEditAndCancel() {
        var reconnectClicks = 0
        var retryClicks = 0

        composeRule.setContent {
            MaterialTheme {
                OutboxMessageCard(
                    message =
                        failedOutboxMessage(
                            id = "op-auth",
                            accountId = "acc-1",
                            subject = "Q4 Invoice",
                            lastError = "authentication failed: 535 invalid credentials",
                        ),
                    accountEmail = "billing@company.org",
                    formattedTime = "14:22",
                    isBusy = false,
                    onReschedule = {},
                    onRetry = { retryClicks++ },
                    onReconnect = { reconnectClicks++ },
                    onEdit = {},
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        val reconnectLabel = context.getString(R.string.outbox_action_reconnect)
        val retryLabel = context.getString(R.string.outbox_action_retry)
        val editLabel = context.getString(R.string.outbox_action_edit)
        val cancelLabel = context.getString(R.string.outbox_action_cancel)
        val authErrorCopy = context.getString(R.string.error_auth)

        composeRule.onNodeWithText(authErrorCopy).assertIsDisplayed()
        composeRule.onNodeWithText(reconnectLabel).assertIsDisplayed()
        composeRule.onNodeWithText(retryLabel).assertDoesNotExist()
        composeRule.onNodeWithText(editLabel).assertIsDisplayed()
        composeRule.onNodeWithText(cancelLabel).assertIsDisplayed()

        composeRule.onNodeWithText(reconnectLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, reconnectClicks)
        assertEquals(0, retryClicks)
    }

    @Test
    fun outboxMessageCard_networkFailureKeepsRetryInsteadOfReconnect() {
        var reconnectClicks = 0
        var retryClicks = 0

        composeRule.setContent {
            MaterialTheme {
                OutboxMessageCard(
                    message =
                        failedOutboxMessage(
                            id = "op-net",
                            accountId = "acc-1",
                            subject = "Weekly Notes",
                            lastError = "network connection timed out",
                        ),
                    accountEmail = "alex@personal.me",
                    formattedTime = "13:05",
                    isBusy = false,
                    onReschedule = {},
                    onRetry = { retryClicks++ },
                    onReconnect = { reconnectClicks++ },
                    onEdit = {},
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        val reconnectLabel = context.getString(R.string.outbox_action_reconnect)
        val retryLabel = context.getString(R.string.outbox_action_retry)

        composeRule.onNodeWithText(retryLabel).assertIsDisplayed()
        composeRule.onNodeWithText(reconnectLabel).assertDoesNotExist()

        composeRule.onNodeWithText(retryLabel).performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryClicks)
        assertEquals(0, reconnectClicks)
    }

    @Test
    fun outboxScreen_reconnectActionInvokesCallbackWithMessageAccountId() {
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
            gateway.enqueueFakeOutbox(
                draft =
                    Draft(
                        accountId = "acc-1",
                        to = listOf(Address("Alex", "alex@acme.io")),
                        subject = "Q4 Invoice",
                        bodyText = "See attached.",
                    ),
                status = OutboxStatus.FAILED,
                lastError = "535 5.7.8 Authentication failed",
            )
        }
        val vm = OutboxViewModel(repo, settings)
        val reconnectedAccounts = mutableListOf<String>()

        composeRule.setContent {
            MaterialTheme {
                OutboxScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onBack = {},
                    onOpenCompose = {},
                    onEditDraft = { _, _ -> },
                    onReconnectAccount = { accountId -> reconnectedAccounts += accountId },
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val reconnectLabel = context.getString(R.string.outbox_action_reconnect)
        composeRule.onNodeWithText(reconnectLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("acc-1"), reconnectedAccounts)
    }
}
