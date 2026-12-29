package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.thread.ThreadViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createEnv(
        testScope: CoroutineScope,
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
            )
        return Triple(gateway, settings, repo)
    }

    @Test
    fun userSettingsDefaultsConversationViewToTrueAndTogglesCleanly() =
        runTest {
            assertTrue(UserSettings().conversationView)
            val settings = InMemorySettingsRepository()
            assertTrue(settings.settings.value.conversationView)

            settings.setConversationView(false)
            assertFalse(settings.settings.value.conversationView)

            settings.setConversationView(true)
            assertTrue(settings.settings.value.conversationView)
        }

    @Test
    fun mailboxViewModelReloadsWhenConversationViewTogglesAndDisablesBursts() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Grouped mode: thread 201 (emails 101 and 102) appears as a single row with messageCount = 2.
            val groupedRows =
                vm.uiState.value.threads
                    .filter { it.threadId == "201" }
            assertEquals(1, groupedRows.size)
            assertEquals(2, groupedRows.single().messageCount)
            assertEquals("1:201", groupedRows.single().key)

            // Disable conversation view -> immediate reload expands thread 201 into two individual rows.
            settings.setConversationView(false)
            advanceUntilIdle()

            val unthreadedRows =
                vm.uiState.value.threads
                    .filter { it.threadId == "201" }
            assertEquals(2, unthreadedRows.size)
            assertEquals(listOf("102", "101"), unthreadedRows.map { it.latest.id })
            assertEquals(listOf("1:email:102", "1:email:101"), unthreadedRows.map { it.key })
            assertTrue(unthreadedRows.all { it.messageCount == 1 })
            assertTrue(
                vm.uiState.value.displayItems
                    .none { it is InboxListItem.BurstBundle },
            )

            // Re-enable conversation view -> groups thread 201 back into a single row.
            settings.setConversationView(true)
            advanceUntilIdle()

            val regroupedRows =
                vm.uiState.value.threads
                    .filter { it.threadId == "201" }
            assertEquals(1, regroupedRows.size)
            assertEquals(2, regroupedRows.single().messageCount)
        }

    @Test
    fun unthreadedArchiveAffectsOnlyTargetMessageAndPreservesSibling() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val row102 =
                vm.uiState.value.threads
                    .first { it.latest.id == "102" }
            vm.archiveThread(row102)
            advanceUntilIdle()

            val remainingThread201 =
                vm.uiState.value.threads
                    .filter { it.threadId == "201" }
            assertEquals(listOf("101"), remainingThread201.map { it.latest.id })
        }

    @Test
    fun unthreadedBatchArchiveAffectsOnlySelectedMessageAndPreservesSibling() =
        runTest {
            val (_, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            val row102 =
                vm.uiState.value.threads
                    .first { it.latest.id == "102" }
            vm.toggleSelection(row102.key)
            vm.batchArchive()
            advanceUntilIdle()

            val remainingThread201 =
                vm.uiState.value.threads
                    .filter { it.threadId == "201" }
            assertEquals(listOf("101"), remainingThread201.map { it.latest.id })
        }

    @Test
    fun unthreadedMarkReadAffectsOnlyTargetMessage() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            // Email 101 is initially unread; 102 is initially read.
            val row102 =
                vm.uiState.value.threads
                    .first { it.latest.id == "102" }
            vm.markThreadRead(row102, markRead = false)
            advanceUntilIdle()

            val threadEmailsAfterUnread = gateway.threadEmails("201", contextMailboxId = "1")
            val email101 = threadEmailsAfterUnread.first { it.id == "101" }
            val email102 = threadEmailsAfterUnread.first { it.id == "102" }
            assertFalse(email101.isSeen)
            assertFalse(email102.isSeen)

            // Now mark only 102 read; 101 must remain unread.
            val updatedRow102 =
                vm.uiState.value.threads
                    .first { it.latest.id == "102" }
            vm.markThreadRead(updatedRow102, markRead = true)
            advanceUntilIdle()

            val threadEmailsAfterRead = gateway.threadEmails("201", contextMailboxId = "1")
            assertFalse(threadEmailsAfterRead.first { it.id == "101" }.isSeen)
            assertTrue(threadEmailsAfterRead.first { it.id == "102" }.isSeen)
        }

    @Test
    fun threadViewModelFocusedModeShowsSingleMessageExpandsFullConversationAndArchivesSingleEmail() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "201",
                    mailboxId = "1",
                    focusedEmailId = "102",
                )
            advanceUntilIdle()

            val initialState = vm.uiState.value
            assertFalse(initialState.isLoading)
            assertEquals("102", initialState.focusedEmailId)
            assertFalse(initialState.isFullConversationExpanded)
            assertEquals(1, initialState.hiddenSiblingCount)
            assertEquals(listOf("102"), initialState.emails.map { it.id })
            // Unread sibling 101 must NOT be auto-marked read while only 102 is viewed.
            val siblingBeforeExpand = gateway.threadEmails("201", contextMailboxId = "1").first { it.id == "101" }
            assertFalse(siblingBeforeExpand.isSeen)

            // Expanding full conversation reveals both 101 and 102.
            vm.expandFullConversation()
            advanceUntilIdle()

            val expandedState = vm.uiState.value
            assertTrue(expandedState.isFullConversationExpanded)
            assertEquals(0, expandedState.hiddenSiblingCount)
            assertEquals(listOf("101", "102"), expandedState.emails.map { it.id })

            // In a fresh focused reader, archiving archives only focused email 102, leaving 101 in inbox.
            val focusedArchiveVm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "201",
                    mailboxId = "1",
                    focusedEmailId = "102",
                )
            advanceUntilIdle()
            focusedArchiveVm.archive()
            advanceUntilIdle()

            val remainingInInbox = gateway.threadEmails("201", contextMailboxId = "1")
            assertEquals(listOf("101"), remainingInInbox.map { it.id })
        }

    @Test
    fun threadViewModelFocusedModePinStateIgnoresPinnedSiblingAndUpdatesOnExpand() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            // Pin sibling 101 only; focused message 102 remains unpinned.
            gateway.setKeywords(emailIds = listOf("101"), add = listOf(Keyword.PINNED))

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "201",
                    mailboxId = "1",
                    focusedEmailId = "102",
                )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isPinned)

            // Toggling pin pins only focused email 102.
            vm.togglePin()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isPinned)
            val pinnedAfterPin =
                gateway.listPinnedThreads(scope = ThreadScope.Mailbox("1"), groupByThread = false).map { it.latest.id }.toSet()
            assertTrue("101" in pinnedAfterPin)
            assertTrue("102" in pinnedAfterPin)

            // Toggling pin off unpins only 102 and leaves sibling 101 pinned.
            vm.togglePin()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isPinned)
            val pinnedAfterUnpin =
                gateway.listPinnedThreads(scope = ThreadScope.Mailbox("1"), groupByThread = false).map { it.latest.id }.toSet()
            assertTrue("101" in pinnedAfterUnpin)
            assertFalse("102" in pinnedAfterUnpin)

            // Expanding full conversation refreshes pin state to reflect thread-wide pin (sibling 101 is pinned).
            vm.expandFullConversation()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isFullConversationExpanded)
            assertTrue(vm.uiState.value.isPinned)
        }

    @Test
    fun threadViewModelConfirmNotSpamAlsoUnblockMovesOnlyFocusedMessageAndUndoRestoresBoth() =
        runTest {
            val (gateway, settings, repo) = createEnv(backgroundScope)
            settings.setConversationView(false)
            repo.boot()

            val junkMailbox = gateway.listMailboxes().first { it.role == MailboxRole.JUNK }
            gateway.moveThread(mailboxId = "1", threadId = "201", destination = Destination.Junk, holdMs = 0)
            val emailsInJunk = gateway.threadEmails("201", contextMailboxId = junkMailbox.id)
            assertEquals(setOf("101", "102"), emailsInJunk.map { it.id }.toSet())

            val email101 = emailsInJunk.first { it.id == "101" }
            val senderEmail = email101.from.first().email
            gateway.blockSender(accountId = email101.accountId, senderEmail = senderEmail)
            repo.refreshStreamRules()
            advanceUntilIdle()

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "201",
                    mailboxId = junkMailbox.id,
                    focusedEmailId = "101",
                )
            advanceUntilIdle()

            assertTrue(vm.isSenderBlocked(email101.accountId, senderEmail))
            vm.requestNotSpam()
            advanceUntilIdle()
            assertEquals(
                senderEmail.lowercase(),
                vm.uiState.value.pendingNotSpamUnblockTarget
                    ?.senderEmail,
            )

            vm.confirmNotSpam(undoMessage = "Moved to Inbox and unblocked", alsoUnblock = true)
            advanceUntilIdle()

            // Only focused email 101 moved out of Junk; sibling 102 remains in Junk.
            assertEquals(listOf("102"), gateway.threadEmails("201", contextMailboxId = junkMailbox.id).map { it.id })
            assertEquals(listOf("101"), gateway.threadEmails("201", contextMailboxId = "1").map { it.id })
            assertFalse(vm.isSenderBlocked(email101.accountId, senderEmail))

            // Undo restores both the moved message back to Junk and the sender block rule.
            repo.undoManager.undo()
            advanceUntilIdle()
            assertEquals(setOf("101", "102"), gateway.threadEmails("201", contextMailboxId = junkMailbox.id).map { it.id }.toSet())
            assertTrue(gateway.threadEmails("201", contextMailboxId = "1").isEmpty())
            assertTrue(vm.isSenderBlocked(email101.accountId, senderEmail))
        }
}
