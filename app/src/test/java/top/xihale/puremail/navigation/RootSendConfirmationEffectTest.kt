package top.xihale.puremail.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.ui.components.PureMailSnackbarHost

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootSendConfirmationEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun scheduledSendEventShowsConfirmationPillAndUndoMovesToDrafts() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = scope),
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            runBlocking { repo.boot() }
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            composeRule.setContent {
                MaterialTheme {
                    val snackbarHostState = remember { SnackbarHostState() }
                    RootSendConfirmationEffect(
                        mailRepository = repo,
                        settingsRepository = settings,
                        snackbarHostState = snackbarHostState,
                    )
                    PureMailSnackbarHost(hostState = snackbarHostState)
                }
            }
            composeRule.waitForIdle()

            runBlocking {
                repo.scheduleSend(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Maya", "maya@studio.co")),
                            subject = "Roadmap",
                            bodyText = "See you tomorrow",
                        ),
                    scheduledAtMillis = System.currentTimeMillis() + 3_600_000L,
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Scheduled for", substring = true).assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Scheduled send moved to Drafts").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun undoFailureShowsErrorSnackbarInsteadOfSwallowingException() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingCancelGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun cancelScheduledSend(
                        opId: String,
                        attachmentDirectory: String,
                    ): Unit = throw IllegalStateException("Already sending")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingCancelGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = scope),
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            runBlocking { repo.boot() }
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            composeRule.setContent {
                MaterialTheme {
                    val snackbarHostState = remember { SnackbarHostState() }
                    RootSendConfirmationEffect(
                        mailRepository = repo,
                        settingsRepository = settings,
                        snackbarHostState = snackbarHostState,
                    )
                    PureMailSnackbarHost(hostState = snackbarHostState)
                }
            }
            composeRule.waitForIdle()

            runBlocking {
                repo.scheduleSend(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Maya", "maya@studio.co")),
                            subject = "Roadmap",
                            bodyText = "See you tomorrow",
                        ),
                    scheduledAtMillis = System.currentTimeMillis() + 3_600_000L,
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Undo").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            composeRule.onNodeWithText("Undo").performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Could not cancel scheduled send").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendQueuedEventShowsSendingSnackbar() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = scope),
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            runBlocking { repo.boot() }
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            composeRule.setContent {
                MaterialTheme {
                    val snackbarHostState = remember { SnackbarHostState() }
                    RootSendConfirmationEffect(
                        mailRepository = repo,
                        settingsRepository = settings,
                        snackbarHostState = snackbarHostState,
                    )
                    PureMailSnackbarHost(hostState = snackbarHostState)
                }
            }
            composeRule.waitForIdle()

            runBlocking {
                repo.send(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Maya", "maya@studio.co")),
                            subject = "Quick note",
                            bodyText = "Sending now",
                        ),
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithText("Sending…").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
        } finally {
            scope.cancel()
        }
    }
}
