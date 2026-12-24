package top.xihale.puremail.feature.outbox

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.inbox.MainDispatcherRule

@OptIn(ExperimentalCoroutinesApi::class)
class OutboxViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun sampleDraft(accountId: String): Draft =
        Draft(
            accountId = accountId,
            to = listOf(Address("Alice", "alice@example.com")),
            subject = "Quarterly report",
            bodyText = "Attached is the report.",
        )

    @Test
    fun retryCancelEditAndRetryAllEmitMappedErrorResourcesOnFailure() =
        runTest(mainDispatcherRule.dispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var retryFailure: Throwable = MailCoreException.Network("tcp connect refused")
            var cancelFailure: Throwable = MailCoreException.Auth()
            var editFailure: Throwable = IllegalStateException("raw sqlite failure")

            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun retryOutboxMessage(opId: String): Unit = throw retryFailure

                    override suspend fun cancelOutboxMessage(opId: String): Unit = throw cancelFailure

                    override suspend fun editOutboxMessage(
                        opId: String,
                        attachmentDirectory: String,
                    ): Draft = throw editFailure
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                )
            repo.boot()
            val accountId =
                repo.accounts.value
                    .first()
                    .id
            val failedMsg =
                delegate.enqueueFakeOutbox(
                    draft = sampleDraft(accountId),
                    status = OutboxStatus.FAILED,
                    lastError = "server: 550 mailbox unavailable",
                )
            advanceUntilIdle()

            val vm = OutboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.snackbarEvents.test {
                vm.retry(failedMsg.id)
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.error_network), awaitItem())

                vm.cancel(failedMsg.id)
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.error_auth), awaitItem())

                var loadedDraft: Draft? = null
                vm.edit(failedMsg.id, "/tmp/attachments") { loadedDraft = it }
                advanceUntilIdle()
                assertEquals(null, loadedDraft)
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_action_failed), awaitItem())

                retryFailure = MailCoreException.Server("SMTP 554 rejected")
                vm.retryAll()
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.error_server), awaitItem())

                cancelAndIgnoreRemainingEvents()
            }

            assertTrue(vm.busyOpIds.value.isEmpty())
        }

    @Test
    fun retryCancelAndEditEmitSuccessEventsWhenRepositorySucceeds() =
        runTest(mainDispatcherRule.dispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                )
            repo.boot()
            val accountId =
                repo.accounts.value
                    .first()
                    .id
            val first =
                gateway.enqueueFakeOutbox(
                    draft = sampleDraft(accountId),
                    status = OutboxStatus.FAILED,
                    lastError = "network: timeout",
                )
            val second =
                gateway.enqueueFakeOutbox(
                    draft = sampleDraft(accountId),
                    status = OutboxStatus.FAILED,
                    lastError = "send interrupted while in progress",
                )
            val third =
                gateway.enqueueFakeOutbox(
                    draft = sampleDraft(accountId),
                    status = OutboxStatus.FAILED,
                    lastError = "server: temporary failure",
                )
            advanceUntilIdle()

            val vm = OutboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.snackbarEvents.test {
                vm.retry(first.id)
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_retrying), awaitItem())

                vm.cancel(second.id)
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_cancelled), awaitItem())

                var loadedDraft: Draft? = null
                vm.edit(third.id, "/tmp/attachments") { loadedDraft = it }
                advanceUntilIdle()
                assertNotNull(loadedDraft)
                assertEquals("Quarterly report", loadedDraft?.subject)

                cancelAndIgnoreRemainingEvents()
            }
        }
}
