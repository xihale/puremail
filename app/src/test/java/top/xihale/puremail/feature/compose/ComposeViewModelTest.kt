package top.xihale.puremail.feature.compose

import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `mailto URI prefills recipients, cc, subject, and body`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(
            UserSettings(
                signatures = mapOf("acc-1" to "Cheers,\nAlex"),
                sentFromFooter = true,
            ),
        )
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(
            mailRepository = repo,
            settingsRepository = settings,
            initialParams = ComposeInitialParams(
                mode = ComposeMode.NEW,
                mailtoUri = "mailto:alice@example.com,bob@example.com?cc=carol@example.com&subject=Hello%20World&body=Test%20body",
            ),
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf("alice@example.com", "bob@example.com"), state.to.map { it.email })
        assertEquals(listOf("carol@example.com"), state.cc.map { it.email })
        assertTrue(state.showCcBcc)
        assertEquals("Hello World", state.subject)
        assertEquals("Test body", state.body)
        assertEquals("Cheers,\nAlex", state.signature)
        assertTrue(state.includeSentFromFooter)
    }

    @Test
    fun `replyAll populates To and Cc excluding self and sends draft with signature`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(
            UserSettings(signatures = mapOf("acc-2" to "Alex Mercer\nSoluce")),
        )
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        // Email 105 is in thread 204 (work account acc-2): from samir@soluce.io, to alex.mercer@soluce.io, cc eng@soluce.io
        val vm = ComposeViewModel(
            mailRepository = repo,
            settingsRepository = settings,
            initialParams = ComposeInitialParams(
                mode = ComposeMode.REPLY_ALL,
                replyToEmailId = "105",
                threadId = "204",
                mailboxId = "11",
            ),
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("acc-2", state.selectedAccountId)
        assertEquals(listOf("samir@soluce.io"), state.to.map { it.email })
        assertEquals(listOf("eng@soluce.io"), state.cc.map { it.email })
        assertTrue(state.subject.startsWith("Re:"))
        assertNotNull(state.quotedText)

        vm.updateBody("Sounds good, see you at 10!")
        vm.send()
        advanceTimeBy(5_001L)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.sentSuccess)
        assertEquals(1, gateway.sentDrafts.size)
        val sent = gateway.sentDrafts.first()
        assertEquals("acc-2", sent.accountId)
        assertEquals("105", sent.inReplyToEmailId)
        assertTrue(sent.bodyText.contains("Sounds good, see you at 10!"))
        assertTrue(sent.bodyText.contains("-- \nAlex Mercer\nSoluce"))
        assertTrue(sent.bodyText.contains("On earlier message"))
    }

    @Test
    fun `recipient chip entry, dedup, attachments, undo, and saveDraft work`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(
            UserSettings(
                identities = mapOf(
                    "acc-1" to listOf(AccountIdentity("id-1", "Alex Alias", "alias@openmailbox.dev")),
                ),
            ),
        )
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(repo, settings)
        advanceUntilIdle()

        // Identities include primary + alias
        assertEquals(2, vm.uiState.value.availableFromIdentities.size)

        // Adding recipient via comma commits chip & deduplicates
        vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
        vm.updateRecipientInput(RecipientField.TO, "MAYA@DESIGN.STUDIO,")
        assertEquals(1, vm.uiState.value.to.size)

        // Attachment add & remove
        val att = OutgoingAttachment("/tmp/report.pdf", "report.pdf", "application/pdf")
        vm.addAttachments(listOf(att))
        assertEquals(1, vm.uiState.value.attachments.size)

        // Body update & undo
        vm.updateBody("First version")
        vm.updateBody("Second version")
        assertTrue(vm.uiState.value.canUndoBody)
        vm.undoBody()
        assertEquals("First version", vm.uiState.value.body)

        // Save draft
        vm.saveDraft()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.draftSaved)
        assertEquals(1, gateway.savedDrafts.size)
        assertEquals("report.pdf", gateway.savedDrafts.first().attachments.first().filename)

        vm.removeAttachment(att.path)
        assertTrue(vm.uiState.value.attachments.isEmpty())
        vm.removeRecipient(RecipientField.TO, "maya@design.studio")
        assertTrue(vm.uiState.value.to.isEmpty())
    }

    @Test
    fun `send without recipients surfaces validation error`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(repo, settings)
        advanceUntilIdle()

        vm.updateSubject("No recipient")
        vm.send()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.sentSuccess)
        assertNotNull(vm.uiState.value.error)
        assertEquals(0, gateway.sentDrafts.size)

        vm.clearError()
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `send and saveDraft abort with visible error when unparsed invalid recipient remains`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(repo, settings)
        advanceUntilIdle()

        vm.updateRecipientInput(RecipientField.TO, "valid@example.com,")
        vm.updateRecipientInput(RecipientField.CC, "not-an-email")
        vm.updateSubject("Test")

        vm.send()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.sentSuccess)
        assertNotNull(vm.uiState.value.error)
        assertEquals(0, gateway.sentDrafts.size)

        vm.saveDraft()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.draftSaved)
        assertNotNull(vm.uiState.value.error)
        assertEquals(0, gateway.savedDrafts.size)
    }

    @Test
    fun `shouldConfirmDiscard is true when opened with sharedAttachments and false for clean empty draft`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val emptyVm = ComposeViewModel(repo, settings)
        advanceUntilIdle()
        assertFalse(emptyVm.uiState.value.shouldConfirmDiscard)

        val sharedAttachment = OutgoingAttachment(
            path = "/tmp/shared-photo.jpg",
            filename = "shared-photo.jpg",
            mimeType = "image/jpeg",
        )
        val sharedVm = ComposeViewModel(
            mailRepository = repo,
            settingsRepository = settings,
            initialParams = ComposeInitialParams(
                mode = ComposeMode.NEW,
                sharedAttachments = listOf(sharedAttachment),
            ),
        )
        assertTrue(sharedVm.uiState.value.shouldConfirmDiscard)
        advanceUntilIdle()
        assertFalse(sharedVm.uiState.value.hasUnsavedChanges)
        assertTrue(sharedVm.uiState.value.shouldConfirmDiscard)
    }

    @Test
    fun `send with default undo delay holds delivery until hold expires`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 5))
        val undoManager = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(repo, settings)
        advanceUntilIdle()

        vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
        vm.updateSubject("Delayed hello")
        vm.updateBody("Hold me for 5 seconds")

        vm.send()
        runCurrent()

        assertTrue(vm.uiState.value.sentSuccess)
        assertEquals(0, gateway.sentDrafts.size)
        assertNotNull(undoManager.activeEntry.value)
        assertEquals(MailRepository.DEFAULT_SENDING_UNDO_MESSAGE, undoManager.activeEntry.value?.message)
        assertTrue(undoManager.activeEntry.value?.showProgress == true)
        assertEquals(5_000L, undoManager.activeEntry.value?.holdMs)

        advanceTimeBy(4_999L)
        runCurrent()
        assertEquals(0, gateway.sentDrafts.size)

        advanceTimeBy(2L)
        runCurrent()
        assertEquals(1, gateway.sentDrafts.size)
        assertEquals("Delayed hello", gateway.sentDrafts.first().subject)
        assertNull(undoManager.activeEntry.value)
    }

    @Test
    fun `undo during send hold cancels delivery and restores full draft state`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(
            UserSettings(
                undoSendDelaySeconds = 10,
                identities = mapOf(
                    "acc-2" to listOf(AccountIdentity("id-alias", "Alex Work Alias", "alias@soluce.io")),
                ),
            ),
        )
        val undoManager = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
        repo.boot()
        advanceUntilIdle()

        var reopenedParams: ComposeInitialParams? = null
        val vm = ComposeViewModel(
            mailRepository = repo,
            settingsRepository = settings,
            initialParams = ComposeInitialParams(
                mode = ComposeMode.REPLY_ALL,
                replyToEmailId = "105",
                threadId = "204",
                mailboxId = "11",
            ),
            onUndoSend = { reopenedParams = it },
        )
        advanceUntilIdle()

        val alias = vm.uiState.value.availableFromIdentities.first { it.email == "alias@soluce.io" }
        vm.selectFromIdentity(alias)
        vm.updateRecipientInput(RecipientField.BCC, "audit@soluce.io,")
        vm.updateSubject("Custom edited subject")
        vm.updateBody("Edited reply body")
        val attachment = OutgoingAttachment("/tmp/spec.pdf", "spec.pdf", "application/pdf")
        vm.addAttachments(listOf(attachment))

        vm.send()
        runCurrent()
        assertTrue(vm.uiState.value.sentSuccess)
        assertEquals(0, gateway.sentDrafts.size)

        advanceTimeBy(3_000L)
        assertTrue(undoManager.undo())
        runCurrent()

        val restored = reopenedParams
        assertNotNull(restored)
        assertEquals(ComposeMode.REPLY_ALL, restored!!.mode)
        assertEquals("acc-2", restored.accountId)
        assertEquals("105", restored.replyToEmailId)
        assertEquals("Custom edited subject", restored.prefillSubject)
        assertEquals("Edited reply body", restored.prefillBody)
        assertEquals(listOf(attachment), restored.sharedAttachments)
        assertEquals("alias@soluce.io", restored.prefillFromEmail)
        assertTrue(restored.restoreExactPrefill)

        // Ensure timer expiry does not send after undo
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(0, gateway.sentDrafts.size)

        // Reopen a new ComposeViewModel with the restored params and verify nothing is overwritten
        val restoredVm = ComposeViewModel(
            mailRepository = repo,
            settingsRepository = settings,
            initialParams = restored,
        )
        advanceUntilIdle()
        val restoredState = restoredVm.uiState.value
        assertEquals("acc-2", restoredState.selectedAccountId)
        assertEquals("alias@soluce.io", restoredState.selectedFrom?.email)
        assertEquals(listOf("samir@soluce.io"), restoredState.to.map { it.email })
        assertEquals(listOf("eng@soluce.io"), restoredState.cc.map { it.email })
        assertEquals(listOf("audit@soluce.io"), restoredState.bcc.map { it.email })
        assertEquals("Custom edited subject", restoredState.subject)
        assertEquals("Edited reply body", restoredState.body)
        assertEquals(listOf(attachment), restoredState.attachments)
        assertEquals("105", restoredState.inReplyToEmailId)
        assertNotNull(restoredState.quotedText)
        assertTrue(restoredState.hasUnsavedChanges)
    }

    @Test
    fun `send with zero undo delay sends immediately without undo entry`() = runTest(testDispatcher) {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
        val undoManager = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
        repo.boot()
        advanceUntilIdle()

        val vm = ComposeViewModel(repo, settings)
        advanceUntilIdle()

        vm.updateRecipientInput(RecipientField.TO, "instant@example.com,")
        vm.updateSubject("Instant send")
        vm.updateBody("No delay")

        vm.send()
        runCurrent()

        assertTrue(vm.uiState.value.sentSuccess)
        assertEquals(1, gateway.sentDrafts.size)
        assertEquals("Instant send", gateway.sentDrafts.first().subject)
        assertNull(undoManager.activeEntry.value)
    }
}
