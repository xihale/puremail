package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.thread.ThreadSheet
import top.xihale.puremail.feature.thread.ThreadViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class SpamAndBlockSenderTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createEnv(
        testScope: kotlinx.coroutines.CoroutineScope,
        onEmailsHandled: ((Collection<String>) -> Unit)? = null,
        onStreamNotificationsHandled: ((Collection<Int>) -> Unit)? = null,
    ): Triple<FakeMailCoreGateway, InMemorySettingsRepository, MailRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val undoManager = UndoManager(scope = testScope, defaultHoldMs = 5_000L)
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = undoManager,
                scope = testScope,
                onEmailsHandled = onEmailsHandled,
                onStreamNotificationsHandled = onStreamNotificationsHandled,
            )
        return Triple(gateway, settings, repo)
    }

    private suspend fun FakeMailCoreGateway.hasThread(
        mailboxId: String,
        threadId: String,
    ): Boolean = listThreads(ThreadScope.Mailbox(mailboxId)).threads.any { it.threadId == threadId }

    @Test
    fun threadReportSpamMovesToJunkAndUndoRestoresToInbox() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junk = repo.mailboxes.value.first { it.role == MailboxRole.JUNK }

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = inbox.id)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.emails
                    .isNotEmpty(),
            )

            vm.reportSpam(undoMessage = "Reported as spam")
            advanceUntilIdle()

            assertFalse(gateway.hasThread(inbox.id, "201"))
            assertTrue(gateway.hasThread(junk.id, "201"))
            assertEquals(
                "Reported as spam",
                repo.undoManager.activeEntry.value
                    ?.message,
            )

            repo.undoManager.undo()
            advanceUntilIdle()

            assertTrue(gateway.hasThread(inbox.id, "201"))
            assertFalse(gateway.hasThread(junk.id, "201"))
        }

    @Test
    fun blockSenderWithReportSpamPersistsRuleMovesThreadAndUndoReversesBoth() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junk = repo.mailboxes.value.first { it.role == MailboxRole.JUNK }

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = inbox.id)
            advanceUntilIdle()

            val email =
                vm.uiState.value.emails
                    .first()
            val senderEmail = email.from.first().email
            assertFalse(repo.isOwnAccountEmail(senderEmail))

            vm.openBlockSenderSheet(email.accountId, senderEmail)
            assertEquals(ThreadSheet.BLOCK_SENDER, vm.uiState.value.activeSheet)
            assertEquals(
                senderEmail.lowercase(),
                vm.uiState.value.blockSenderTarget
                    ?.senderEmail,
            )

            vm.confirmBlockSender(
                reportAsSpam = true,
                undoMessage = "Blocked $senderEmail",
            )
            advanceUntilIdle()

            assertNull(vm.uiState.value.activeSheet)
            assertTrue(vm.isSenderBlocked(email.accountId, senderEmail))
            val blockedRules = repo.listBlockedSenders()
            assertTrue(
                blockedRules.any {
                    it.scopeKind == StreamScopeKind.SENDER &&
                        it.deliveryMode == DeliveryMode.BLOCK &&
                        it.scopeValue == senderEmail.lowercase()
                },
            )
            assertFalse(gateway.hasThread(inbox.id, "201"))
            assertTrue(gateway.hasThread(junk.id, "201"))

            // Undo reverses BOTH the block rule and the move to Junk.
            repo.undoManager.undo()
            advanceUntilIdle()

            assertFalse(vm.isSenderBlocked(email.accountId, senderEmail))
            assertTrue(repo.listBlockedSenders().none { it.scopeValue == senderEmail.lowercase() })
            assertTrue(gateway.hasThread(inbox.id, "201"))
            assertFalse(gateway.hasThread(junk.id, "201"))
        }

    @Test
    fun blockSenderRejectsOwnAccountEmail() =
        runTest {
            val (_, _, repo) = createEnv(backgroundScope)
            repo.boot()

            val ownEmail =
                repo.accounts.value
                    .first()
                    .email
            assertTrue(repo.isOwnAccountEmail(ownEmail))
            assertTrue(repo.isOwnAccountEmail("  ${ownEmail.uppercase()}  "))

            var failed = false
            try {
                repo.blockSenderWithUndo(
                    accountId = null,
                    senderEmail = ownEmail,
                    undoMessage = "Blocked",
                )
            } catch (_: MailCoreException.InvalidInput) {
                failed = true
            }
            assertTrue("Expected blocking own account email to fail", failed)
            assertTrue(repo.listBlockedSenders().isEmpty())
        }

    @Test
    fun notSpamInJunkPromptsUnblockWhenSenderIsBlockedAndSupportsUndo() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junk = repo.mailboxes.value.first { it.role == MailboxRole.JUNK }

            // Move thread 201 to Junk and block its sender.
            val inboxVm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = inbox.id)
            advanceUntilIdle()
            val email =
                inboxVm.uiState.value.emails
                    .first()
            val senderEmail = email.from.first().email
            inboxVm.openBlockSenderSheet(email.accountId, senderEmail)
            inboxVm.confirmBlockSender(reportAsSpam = true, undoMessage = "Blocked")
            advanceUntilIdle()

            // Open the thread from Junk and request "Not spam".
            val junkVm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = junk.id)
            advanceUntilIdle()

            junkVm.requestNotSpam(undoMessage = "Moved to Inbox")
            advanceUntilIdle()

            // Because the sender is blocked, the ViewModel asks whether to also unblock.
            assertNotNull(junkVm.uiState.value.pendingNotSpamUnblockTarget)
            assertEquals(
                senderEmail.lowercase(),
                junkVm.uiState.value.pendingNotSpamUnblockTarget
                    ?.senderEmail,
            )

            junkVm.confirmNotSpam(undoMessage = "Moved to Inbox", alsoUnblock = true)
            advanceUntilIdle()

            assertNull(junkVm.uiState.value.pendingNotSpamUnblockTarget)
            assertFalse(gateway.hasThread(junk.id, "201"))
            assertTrue(gateway.hasThread(inbox.id, "201"))
            assertFalse(junkVm.isSenderBlocked(email.accountId, senderEmail))

            // Undo restores both the Junk location and the block rule.
            repo.undoManager.undo()
            advanceUntilIdle()

            assertTrue(gateway.hasThread(junk.id, "201"))
            assertFalse(gateway.hasThread(inbox.id, "201"))
            assertTrue(junkVm.isSenderBlocked(email.accountId, senderEmail))
        }

    @Test
    fun mailboxSwipeAndBatchReportSpamAndNotSpamWorkWithUndo() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val junk = repo.mailboxes.value.first { it.role == MailboxRole.JUNK }

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()
            vm.selectScope(ThreadScope.Mailbox(inbox.id))
            advanceUntilIdle()

            val firstThread =
                vm.uiState.value.threads
                    .first()
            vm.performSwipeAction(
                thread = firstThread,
                action = SwipeAction.REPORT_SPAM,
                reportSpamUndoMessage = "Reported as spam",
            )
            advanceUntilIdle()

            assertTrue(gateway.hasThread(junk.id, firstThread.threadId))
            assertEquals(
                "Reported as spam",
                repo.undoManager.activeEntry.value
                    ?.message,
            )

            // Switch to Junk and batch mark Not spam.
            vm.selectScope(ThreadScope.Mailbox(junk.id))
            advanceUntilIdle()
            val junkThread =
                vm.uiState.value.threads
                    .first { it.threadId == firstThread.threadId }
            vm.toggleSelection(junkThread.key)
            vm.batchMarkNotSpam { "Moved to Inbox" }
            advanceUntilIdle()

            assertFalse(gateway.hasThread(junk.id, firstThread.threadId))
            assertTrue(gateway.hasThread(inbox.id, firstThread.threadId))
        }

    @Test
    fun unblockRuleWithUndoRemovesAndRestoresBlockRule() =
        runTest {
            val (_, _, repo) = createEnv(backgroundScope)
            repo.boot()

            val rule =
                repo.blockSenderWithUndo(
                    accountId = null,
                    senderEmail = "promo@spam.example",
                    undoMessage = "Blocked promo@spam.example",
                )
            assertEquals(1, repo.listBlockedSenders().size)

            val removed = repo.unblockRuleWithUndo(rule, undoMessage = "Unblocked promo@spam.example")
            assertTrue(removed)
            assertTrue(repo.listBlockedSenders().isEmpty())

            repo.undoManager.undo()
            advanceUntilIdle()

            assertEquals(1, repo.listBlockedSenders().size)
            assertEquals("promo@spam.example", repo.listBlockedSenders().first().scopeValue)
        }

    @Test
    fun blockSenderMovingThreadToJunkDismissesEmailAndStreamNotificationsAndPreservesStreamRule() =
        runTest {
            val handledEmailBatches = mutableListOf<List<String>>()
            val cancelledStreamIds = mutableListOf<List<Int>>()
            val (gateway, settings, repo) =
                createEnv(
                    testScope = backgroundScope,
                    onEmailsHandled = { ids -> handledEmailBatches.add(ids.toList()) },
                    onStreamNotificationsHandled = { ids -> cancelledStreamIds.add(ids.toList()) },
                )
            repo.boot()

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = inbox.id)
            advanceUntilIdle()

            val threadEmails = vm.uiState.value.emails
            assertTrue(threadEmails.isNotEmpty())
            val firstEmail = threadEmails.first()
            val expectedEmailIds = threadEmails.map { it.id }
            val senderEmail = firstEmail.from.first().email
            val streamKey = firstEmail.streamKey ?: "sender:${senderEmail.lowercase()}"
            val summaryNotificationId = 90_321

            gateway.setStreamRule(
                accountId = firstEmail.accountId,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = DeliveryMode.INSTANT,
            )
            gateway.persistNotificationRoutingBatch(
                streamStates =
                    listOf(
                        StreamNotificationState(
                            accountId = firstEmail.accountId,
                            streamKey = streamKey,
                            burstCount = expectedEmailIds.size,
                            windowStartedAt = 1_700_000_000_000L,
                            lastAlertedAt = 1_700_000_000_000L,
                            summaryNotificationId = summaryNotificationId,
                            burstEmailIds = expectedEmailIds,
                        ),
                    ),
                digestItems = emptyList(),
            )

            vm.openBlockSenderSheet(firstEmail.accountId, senderEmail)
            handledEmailBatches.clear()
            cancelledStreamIds.clear()
            vm.confirmBlockSender(
                reportAsSpam = true,
                undoMessage = "Blocked $senderEmail",
            )
            advanceUntilIdle()

            assertEquals(listOf(expectedEmailIds), handledEmailBatches)
            assertEquals(listOf(listOf(summaryNotificationId)), cancelledStreamIds)

            // Existing STREAM rule is preserved alongside the SENDER BLOCK rule.
            assertTrue(
                repo.streamRules.value.any {
                    it.scopeKind == StreamScopeKind.STREAM &&
                        it.scopeValue == streamKey &&
                        it.deliveryMode == DeliveryMode.INSTANT
                },
            )
            assertTrue(
                repo.streamRules.value.any {
                    it.scopeKind == StreamScopeKind.SENDER &&
                        it.scopeValue == senderEmail.lowercase() &&
                        it.deliveryMode == DeliveryMode.BLOCK
                },
            )

            // Undo removes the SENDER BLOCK rule while keeping the preserved STREAM rule intact.
            repo.undoManager.undo()
            advanceUntilIdle()
            assertTrue(
                repo.streamRules.value.none {
                    it.scopeKind == StreamScopeKind.SENDER &&
                        it.deliveryMode == DeliveryMode.BLOCK &&
                        it.scopeValue == senderEmail.lowercase()
                },
            )
            assertTrue(
                repo.streamRules.value.any {
                    it.scopeKind == StreamScopeKind.STREAM &&
                        it.scopeValue == streamKey &&
                        it.deliveryMode == DeliveryMode.INSTANT
                },
            )
        }

    @Test
    fun blockSenderWithoutThreadMoveDoesNotDismissNotifications() =
        runTest {
            val handledEmailBatches = mutableListOf<List<String>>()
            val cancelledStreamIds = mutableListOf<List<Int>>()
            val (_, _, repo) =
                createEnv(
                    testScope = backgroundScope,
                    onEmailsHandled = { ids -> handledEmailBatches.add(ids.toList()) },
                    onStreamNotificationsHandled = { ids -> cancelledStreamIds.add(ids.toList()) },
                )
            repo.boot()

            repo.blockSenderWithUndo(
                accountId = null,
                senderEmail = "quiet-block@spam.example",
                undoMessage = "Blocked quiet-block@spam.example",
            )

            assertTrue(handledEmailBatches.isEmpty())
            assertTrue(cancelledStreamIds.isEmpty())
        }
}
