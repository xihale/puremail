package top.xihale.puremail.feature.outbox

import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
import top.xihale.puremail.core.OutboxMessage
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

                    override suspend fun retryOutboxMessages(opIds: List<String>): Unit = throw retryFailure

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
                vm.edit(failedMsg.id, "/tmp/attachments") { _, draft -> loadedDraft = draft }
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

                var loadedOpId: String? = null
                var loadedDraft: Draft? = null
                vm.edit(third.id, "/tmp/attachments") { opId, draft ->
                    loadedOpId = opId
                    loadedDraft = draft
                }
                advanceUntilIdle()
                assertEquals(third.id, loadedOpId)
                assertNotNull(loadedDraft)
                assertEquals("Quarterly report", loadedDraft?.subject)
                // Non-destructive: entry remains in outbox (paused) until Compose commits or releases.
                assertTrue(gateway.isOutboxEditPaused(third.id))
                assertTrue(repo.outboxMessages.value.any { it.id == third.id })

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun rescheduleAndCancelScheduledToDraftUpdateOutboxAndAlarmWithoutTouchingRetryAll() =
        runTest(mainDispatcherRule.dispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val alarmUpdates = mutableListOf<Long?>()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                    onScheduledSendChanged = { alarmUpdates += it },
                )
            repo.boot()
            val accountId =
                repo.accounts.value
                    .first()
                    .id
            val initialTime = System.currentTimeMillis() + 3_600_000L
            val newTime = System.currentTimeMillis() + 7_200_000L
            val scheduledId = repo.scheduleSend(sampleDraft(accountId), initialTime)
            val failed =
                gateway.enqueueFakeOutbox(
                    draft = sampleDraft(accountId),
                    status = OutboxStatus.FAILED,
                    lastError = "network: timeout",
                )
            advanceUntilIdle()

            val vm = OutboxViewModel(repo, settings)
            advanceUntilIdle()

            vm.snackbarEvents.test {
                // retryAll only retries FAILED items and preserves SCHEDULED items.
                vm.retryAll()
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_retrying_all), awaitItem())
                val scheduledAfterRetryAll = repo.outboxMessages.value.first { it.id == scheduledId }
                assertEquals(OutboxStatus.SCHEDULED, scheduledAfterRetryAll.status)
                assertEquals(initialTime, scheduledAfterRetryAll.scheduledAt)
                assertEquals(
                    OutboxStatus.QUEUED,
                    repo.outboxMessages.value
                        .first { it.id == failed.id }
                        .status,
                )

                // Reschedule updates scheduledAt and notifies alarm scheduler.
                vm.reschedule(scheduledId, newTime)
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_rescheduled), awaitItem())
                assertEquals(
                    newTime,
                    repo.outboxMessages.value
                        .first { it.id == scheduledId }
                        .scheduledAt,
                )
                assertEquals(newTime, alarmUpdates.lastOrNull())

                // Cancel scheduled send moves message back to Drafts and clears alarm.
                vm.cancelScheduledToDraft(scheduledId, "/tmp/attachments")
                advanceUntilIdle()
                assertEquals(OutboxSnackbarEvent(R.string.outbox_snackbar_moved_to_drafts), awaitItem())
                assertTrue(repo.outboxMessages.value.none { it.id == scheduledId })
                assertTrue(gateway.savedDrafts.any { it.subject == "Quarterly report" })
                assertEquals(null, alarmUpdates.lastOrNull())

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun retryAllBatchesMultipleFailedItemsWithSingleCallAndTwoBusyUpdates() =
        runTest(mainDispatcherRule.dispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var singleRetryCalls = 0
            var batchRetryCalls = 0
            var retriedBatchIds: List<String> = emptyList()
            var listOutboxCalls = 0
            val retryGate = CompletableDeferred<Unit>()

            val countingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun retryOutboxMessage(opId: String) {
                        singleRetryCalls += 1
                        delegate.retryOutboxMessage(opId)
                    }

                    override suspend fun retryOutboxMessages(opIds: List<String>) {
                        batchRetryCalls += 1
                        retriedBatchIds = opIds
                        retryGate.await()
                        delegate.retryOutboxMessages(opIds)
                    }

                    override suspend fun listOutbox(accountId: String?): List<OutboxMessage> {
                        listOutboxCalls += 1
                        return delegate.listOutbox(accountId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = countingGateway,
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
            val failedIds =
                (1..20).map { index ->
                    delegate
                        .enqueueFakeOutbox(
                            draft = sampleDraft(accountId).copy(subject = "Failed #$index"),
                            status = OutboxStatus.FAILED,
                            lastError = "network: timeout #$index",
                        ).id
                }
            val scheduledTime = System.currentTimeMillis() + 3_600_000L
            val scheduledId = repo.scheduleSend(sampleDraft(accountId), scheduledTime)
            advanceUntilIdle()

            val vm = OutboxViewModel(repo, settings)
            advanceUntilIdle()

            listOutboxCalls = 0
            val busyEmissions = mutableListOf<Set<String>>()
            vm.busyOpIds.test {
                // Initial empty state.
                assertEquals(emptySet<String>(), awaitItem())

                vm.retryAll()
                runCurrent()
                val busySet = awaitItem()
                busyEmissions += busySet
                assertEquals(failedIds.toSet(), busySet)

                retryGate.complete(Unit)
                advanceUntilIdle()
                val clearedSet = awaitItem()
                busyEmissions += clearedSet
                assertEquals(emptySet<String>(), clearedSet)

                expectNoEvents()
            }

            assertEquals(0, singleRetryCalls)
            assertEquals(1, batchRetryCalls)
            assertEquals(failedIds.toSet(), retriedBatchIds.toSet())
            // 1 direct refreshOutboxInternal() + 1 from the single CoreEvent.OutboxChanged event (vs 2 * N = 40 before).
            assertEquals(2, listOutboxCalls)
            assertEquals(2, busyEmissions.size)
            assertTrue(
                failedIds.all { id ->
                    repo.outboxMessages.value
                        .first { it.id == id }
                        .status == OutboxStatus.QUEUED
                },
            )
            assertEquals(
                OutboxStatus.SCHEDULED,
                repo.outboxMessages.value
                    .first { it.id == scheduledId }
                    .status,
            )
        }
}
