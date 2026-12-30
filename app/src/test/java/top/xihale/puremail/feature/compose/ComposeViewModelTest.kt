package top.xihale.puremail.feature.compose

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.SavedAttachmentResult
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.FileLocalDraftFallbackStore
import top.xihale.puremail.data.InMemoryLocalDraftFallbackStore
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.LocalDraftFallbackStore
import top.xihale.puremail.data.LocalFallbackDraft
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.inbox.formatFullDateTime
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.createTempDirectory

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
    fun `mailto URI prefills recipients, cc, subject, and body`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        signatures = mapOf("acc-1" to "Cheers,\nAlex"),
                        sentFromFooter = true,
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            mailtoUri = "mailto:alice@example.com,bob@example.com?cc=carol@example.com&subject=Hello%20World&body=Test%20body",
                        ),
                    savedStateHandle = SavedStateHandle(),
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
    fun `replyAll populates To and Cc excluding self and sends draft with signature`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(signatures = mapOf("acc-2" to "Alex Mercer\nSoluce")),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            // Email 105 is in thread 204 (work account acc-2): from samir@soluce.io, to alex.mercer@soluce.io, cc eng@soluce.io
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY_ALL,
                            replyToEmailId = "105",
                            threadId = "204",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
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

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)
            val sent = gateway.sentDrafts.first()
            assertEquals("acc-2", sent.accountId)
            assertEquals("105", sent.inReplyToEmailId)
            assertTrue(sent.bodyText.contains("Sounds good, see you at 10!"))
            assertTrue(sent.bodyText.contains("-- \nAlex Mercer\nSoluce"))
            assertTrue(sent.bodyText.contains("Samir Patel <samir@soluce.io> wrote:"))
            assertFalse(sent.bodyText.contains("On earlier message"))
        }

    @Test
    fun `recipient chip entry, dedup, attachments, undo, and saveDraft work`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        identities =
                            mapOf(
                                "acc-1" to listOf(AccountIdentity("id-1", "Alex Alias", "alias@openmailbox.dev")),
                            ),
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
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
            runCurrent()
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
            assertEquals(
                "report.pdf",
                gateway.savedDrafts
                    .first()
                    .attachments
                    .first()
                    .filename,
            )

            vm.removeAttachment(att.path)
            assertTrue(
                vm.uiState.value.attachments
                    .isEmpty(),
            )
            vm.removeRecipient(RecipientField.TO, "maya@design.studio")
            assertTrue(
                vm.uiState.value.to
                    .isEmpty(),
            )
        }

    @Test
    fun `send without recipients surfaces validation error`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateSubject("No recipient")
            vm.send()
            advanceUntilIdle()

            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertNotNull(vm.uiState.value.error)
            assertEquals(0, gateway.sentDrafts.size)

            vm.clearError()
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `send and saveDraft abort with visible error when unparsed invalid recipient remains`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "valid@example.com,")
            vm.updateRecipientInput(RecipientField.CC, "not-an-email")
            vm.updateSubject("Test")

            vm.send()
            advanceUntilIdle()
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertNotNull(vm.uiState.value.error)
            assertEquals(0, gateway.sentDrafts.size)

            vm.saveDraft()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.draftSaved)
            assertNotNull(vm.uiState.value.error)
            assertEquals(0, gateway.savedDrafts.size)
        }

    @Test
    fun `shouldConfirmDiscard is true when opened with sharedAttachments and false for clean empty draft`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val emptyVm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()
            assertFalse(emptyVm.uiState.value.shouldConfirmDiscard)

            val sharedAttachment =
                OutgoingAttachment(
                    path = "/tmp/shared-photo.jpg",
                    filename = "shared-photo.jpg",
                    mimeType = "image/jpeg",
                )
            val sharedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            sharedAttachments = listOf(sharedAttachment),
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            assertTrue(sharedVm.uiState.value.shouldConfirmDiscard)
            advanceUntilIdle()
            assertFalse(sharedVm.uiState.value.hasUnsavedChanges)
            assertTrue(sharedVm.uiState.value.shouldConfirmDiscard)
        }

    @Test
    fun `send with default undo delay holds delivery until hold expires`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 5))
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
            vm.updateSubject("Delayed hello")
            vm.updateBody("Hold me for 5 seconds")

            vm.send()
            runCurrent()

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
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
    fun `undo during send hold cancels delivery and restores full draft state`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 10,
                        identities =
                            mapOf(
                                "acc-2" to listOf(AccountIdentity("id-alias", "Alex Work Alias", "alias@soluce.io")),
                            ),
                    ),
                )
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            var reopenedParams: ComposeInitialParams? = null
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY_ALL,
                            replyToEmailId = "105",
                            threadId = "204",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
                    onUndoSend = { reopenedParams = it },
                )
            advanceUntilIdle()

            val alias =
                vm.uiState.value.availableFromIdentities
                    .first { it.email == "alias@soluce.io" }
            vm.selectFromIdentity(alias)
            vm.updateRecipientInput(RecipientField.BCC, "audit@soluce.io,")
            vm.updateSubject("Custom edited subject")
            vm.updateBody("Edited reply body")
            val attachment = OutgoingAttachment("/tmp/spec.pdf", "spec.pdf", "application/pdf")
            vm.addAttachments(listOf(attachment))
            runCurrent()

            vm.send()
            runCurrent()
            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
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
            val restoredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = restored,
                    savedStateHandle = SavedStateHandle(),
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
    fun `send with zero undo delay sends immediately without undo entry`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "instant@example.com,")
            vm.updateSubject("Instant send")
            vm.updateBody("No delay")

            vm.send()
            runCurrent()

            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals("Instant send", gateway.sentDrafts.first().subject)
            assertNull(undoManager.activeEntry.value)
        }

    @Test
    fun `editDraft mode loads recipients, sender identity, subject, body, and reply threading`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        signatures = mapOf("acc-1" to "Cheers,\nAlex"),
                        sentFromFooter = true,
                        identities =
                            mapOf(
                                "acc-1" to listOf(AccountIdentity("id-1", "Alex Alias", "alias@openmailbox.dev")),
                            ),
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val draftsMailbox = gateway.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            gateway.saveDraft(
                Draft(
                    accountId = "acc-1",
                    to = listOf(Address("Maya", "maya@design.studio")),
                    cc = listOf(Address("Sam", "sam@design.studio")),
                    bcc = listOf(Address("Audit", "audit@design.studio")),
                    subject = "Q3 Design Review",
                    bodyText = "Here is the latest draft.\n\n-- \nCheers,\nAlex",
                    from = Address("Alex Alias", "alias@openmailbox.dev"),
                ),
            )
            val draftThread =
                gateway
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox(draftsMailbox.id),
                    ).threads
                    .first()
            val savedDraftId = draftThread.latest.id

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            accountId = "acc-1",
                            draftEmailId = savedDraftId,
                            threadId = draftThread.threadId,
                            mailboxId = draftsMailbox.id,
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(ComposeMode.EDIT_DRAFT, state.mode)
            assertEquals(savedDraftId, state.draftEmailId)
            assertEquals(DraftSaveStatus.SAVED, state.draftSaveStatus)
            assertFalse(state.hasUnsavedChanges)
            assertEquals("alias@openmailbox.dev", state.selectedFrom?.email)
            assertEquals(listOf("maya@design.studio"), state.to.map { it.email })
            assertEquals(listOf("sam@design.studio"), state.cc.map { it.email })
            assertEquals(listOf("audit@design.studio"), state.bcc.map { it.email })
            assertTrue(state.showCcBcc)
            assertEquals("Q3 Design Review", state.subject)
            assertEquals("Here is the latest draft.", state.body)
            assertEquals("Cheers,\nAlex", state.signature)
            assertFalse(state.includeSentFromFooter)
        }

    @Test
    fun `debounced autosave tracks draftEmailId and replaces prior draft on subsequent saves and send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
            vm.updateSubject("Draft v1")
            vm.updateBody("First paragraph")

            // Before debounce expires, no draft has been saved yet.
            advanceTimeBy(300L)
            assertEquals(0, gateway.savedDrafts.size)

            // After debounce expires, first autosave runs and tracks returned draftEmailId.
            advanceTimeBy(300L)
            advanceUntilIdle()
            assertEquals(1, gateway.savedDrafts.size)
            assertNull(gateway.savedDrafts[0].draftEmailId)
            val firstDraftId = vm.uiState.value.draftEmailId
            assertNotNull(firstDraftId)
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

            // Second edit replaces the first draft instead of creating a duplicate.
            vm.updateBody("First paragraph + second paragraph")
            advanceTimeBy(600L)
            advanceUntilIdle()
            assertEquals(2, gateway.savedDrafts.size)
            assertEquals(firstDraftId, gateway.savedDrafts[1].draftEmailId)
            val secondDraftId = vm.uiState.value.draftEmailId
            assertNotNull(secondDraftId)

            // Sending passes the latest tracked draftEmailId so core deletes it.
            vm.send()
            advanceUntilIdle()
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals(secondDraftId, gateway.sentDrafts.first().draftEmailId)
        }

    @Test
    fun `onScreenStop flushes pending autosave immediately without closing Compose`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()

            vm.updateSubject("Urgent notes")
            vm.updateBody("Stopping before debounce fires")
            assertEquals(0, gateway.savedDrafts.size)

            vm.onScreenStop()
            advanceUntilIdle()

            assertEquals(1, gateway.savedDrafts.size)
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
        }

    @Test
    fun `SavedStateHandle recovers recipients, subject, body, draftEmailId, and inReplyToEmailId across process death`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val handle = SavedStateHandle()
            val firstVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = "105",
                            threadId = "204",
                            mailboxId = "11",
                        ),
                    savedStateHandle = handle,
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            firstVm.updateRecipientInput(RecipientField.CC, "extra@soluce.io,")
            firstVm.updateSubject("Re: Custom subject")
            firstVm.updateBody("Unsent reply text surviving process death")
            advanceTimeBy(600L)
            advanceUntilIdle()
            val trackedDraftId = firstVm.uiState.value.draftEmailId
            assertNotNull(trackedDraftId)

            // Simulate Android process death: create a fresh ViewModel with the same SavedStateHandle.
            val recoveredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = "105",
                            threadId = "204",
                            mailboxId = "11",
                        ),
                    savedStateHandle = handle,
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            val recovered = recoveredVm.uiState.value
            assertEquals("acc-2", recovered.selectedAccountId)
            assertEquals(listOf("samir@soluce.io"), recovered.to.map { it.email })
            assertEquals(listOf("extra@soluce.io"), recovered.cc.map { it.email })
            assertEquals("Re: Custom subject", recovered.subject)
            assertEquals("Unsent reply text surviving process death", recovered.body)
            assertEquals(trackedDraftId, recovered.draftEmailId)
            assertEquals("105", recovered.inReplyToEmailId)
        }

    @Test
    fun `discardDraft deletes tracked server draft and transitions to Discarded`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val handle = SavedStateHandle()
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = handle,
                    autosaveDebounceMs = 300L,
                )
            advanceUntilIdle()

            vm.updateSubject("Throwaway draft")
            vm.updateBody("Delete me")
            advanceTimeBy(400L)
            advanceUntilIdle()
            val draftId = vm.uiState.value.draftEmailId
            assertNotNull(draftId)

            vm.discardDraft()
            advanceUntilIdle()

            assertEquals(ComposeStatus.Discarded, vm.uiState.value.status)
            assertNull(vm.uiState.value.draftEmailId)
            assertEquals(listOf(draftId), gateway.deletedDraftIds)
        }

    @Test
    fun `forward extracts multiple attachments, deduplicates shared attachments, and supports per-chip removal before send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val receivedAt = 1_765_850_000_000.0
            val emailId = "901"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-2",
                        threadId = "9901",
                        subject = "Q4 Vendor Invoice & Receipt",
                        from = listOf(Address("Finance Team", "finance@soluce.io")),
                        to = listOf(Address("Alex Mercer", "alex.mercer@soluce.io")),
                        preview = "Attached are the finalized Q4 invoice and receipt.",
                        receivedAt = receivedAt,
                        hasAttachment = true,
                    ),
                mailboxId = "11",
                body =
                    RenderedBody(
                        html = "<p>Attached are the finalized Q4 invoice and receipt.</p>",
                        text = "Attached are the finalized Q4 invoice and receipt.",
                        attachments =
                            listOf(
                                Attachment(0, "Q4_Invoice_2026.pdf", "application/pdf", 248_512.0),
                                Attachment(1, "Receipt_Photo.jpg", "image/jpeg", 98_304.0),
                            ),
                    ),
            )
            val cacheRoot = createTempDirectory("puremail-forward-test").toFile()
            try {
                val expectedDir = File(cacheRoot, "forward-attachments/$emailId").absolutePath
                val duplicateShared =
                    OutgoingAttachment(
                        path = "$expectedDir/Q4_Invoice_2026.pdf",
                        filename = "Q4_Invoice_2026.pdf",
                        mimeType = "application/pdf",
                    )
                val extraShared =
                    OutgoingAttachment(
                        path = "/tmp/extra-notes.txt",
                        filename = "extra-notes.txt",
                        mimeType = "text/plain",
                    )

                val settings =
                    InMemorySettingsRepository(
                        UserSettings(undoSendDelaySeconds = 0, timeFormat = TimeFormatPreference.H24),
                    )
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.FORWARD,
                                replyToEmailId = emailId,
                                threadId = "9901",
                                mailboxId = "11",
                                sharedAttachments = listOf(duplicateShared, extraShared),
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = cacheRoot,
                    )
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(ComposeStatus.Editing, state.status)
                assertNull(state.error)
                assertEquals("Fwd: Q4 Vendor Invoice & Receipt", state.subject)
                assertEquals(
                    listOf("Q4_Invoice_2026.pdf", "extra-notes.txt", "Receipt_Photo.jpg"),
                    state.attachments.map { it.filename },
                )
                assertEquals("$expectedDir/Receipt_Photo.jpg", state.attachments.last().path)

                // Remove one forwarded attachment chip before sending
                vm.removeAttachment("$expectedDir/Receipt_Photo.jpg")
                assertEquals(
                    listOf("Q4_Invoice_2026.pdf", "extra-notes.txt"),
                    vm.uiState.value.attachments
                        .map { it.filename },
                )

                vm.updateRecipientInput(RecipientField.TO, "auditor@soluce.io,")
                vm.send()
                advanceUntilIdle()

                assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
                assertEquals(1, gateway.sentDrafts.size)
                val sent = gateway.sentDrafts.first()
                assertNull(sent.inReplyToEmailId)
                assertEquals(
                    listOf("Q4_Invoice_2026.pdf", "extra-notes.txt"),
                    sent.attachments.map { it.filename },
                )
            } finally {
                cacheRoot.deleteRecursively()
            }
        }

    @Test
    fun `forward falls back to HTML body and formats full From, Date, Subject, and To headers`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val receivedAt = 1_765_850_000_000.0
            val emailId = "902"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-2",
                        threadId = "9902",
                        subject = "Quarterly Update",
                        from = listOf(Address("Finance Team", "finance@soluce.io")),
                        to =
                            listOf(
                                Address("Alex Mercer", "alex.mercer@soluce.io"),
                                Address(null, "ops@soluce.io"),
                            ),
                        preview = "HTML-only summary",
                        receivedAt = receivedAt,
                    ),
                mailboxId = "11",
                body =
                    RenderedBody(
                        html = "<p>Hello <b>team</b>,</p><p>Line 1<br/>Line 2 &amp; more</p>",
                        text = "   ",
                    ),
            )
            val settings = InMemorySettingsRepository(UserSettings(timeFormat = TimeFormatPreference.H24))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.FORWARD,
                            replyToEmailId = emailId,
                            threadId = "9902",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val quoted = vm.uiState.value.quotedText
            assertNotNull(quoted)
            val expectedDate =
                formatFullDateTime(
                    epochMillis = receivedAt,
                    timeFormat = TimeFormatPreference.H24,
                    is24HourSystem = true,
                )
            val expectedBlock =
                buildString {
                    append("---------- Forwarded message ---------\n")
                    append("From: Finance Team <finance@soluce.io>\n")
                    append("Date: $expectedDate\n")
                    append("Subject: Quarterly Update\n")
                    append("To: Alex Mercer <alex.mercer@soluce.io>, ops@soluce.io\n")
                    append("\n")
                    append("Hello team,\n\nLine 1\nLine 2 & more")
                }
            assertEquals(expectedBlock, quoted)
        }

    @Test
    fun `forward omits Date and To headers when receivedAt is non-positive and recipients are empty`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val emailId = "903"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-1",
                        threadId = "9903",
                        subject = "Minimal Email",
                        from = listOf(Address(null, "sender@example.com")),
                        to = emptyList(),
                        preview = "Body text",
                        receivedAt = 0.0,
                    ),
                mailboxId = "1",
                body =
                    RenderedBody(
                        html = null,
                        text = "Body text",
                    ),
            )
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.FORWARD,
                            replyToEmailId = emailId,
                            threadId = "9903",
                            mailboxId = "1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val quoted = vm.uiState.value.quotedText
            assertNotNull(quoted)
            assertFalse(quoted!!.contains("Date:"))
            assertFalse(quoted.contains("To:"))
            assertTrue(quoted.contains("From: sender@example.com\n"))
            assertTrue(quoted.contains("Subject: Minimal Email\n"))
            assertTrue(quoted.endsWith("\n\nBody text"))
        }

    @Test
    fun `forward surfaces non-blocking error on partial attachment extraction failure while keeping extracted attachments`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emailId = "904"
            baseGateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-2",
                        threadId = "9904",
                        subject = "Partial Attachment Failure",
                        from = listOf(Address("Finance Team", "finance@soluce.io")),
                        to = listOf(Address("Alex Mercer", "alex.mercer@soluce.io")),
                        preview = "See attached files.",
                        receivedAt = 1_765_850_000_000.0,
                        hasAttachment = true,
                    ),
                mailboxId = "11",
                body =
                    RenderedBody(
                        html = null,
                        text = "See attached files.",
                        attachments =
                            listOf(
                                Attachment(0, "ok-invoice.pdf", "application/pdf", 120_000.0),
                                Attachment(1, "broken-receipt.jpg", "image/jpeg", 80_000.0),
                            ),
                    ),
            )
            val failingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachment(
                        emailId: String,
                        index: Int,
                        directory: String,
                    ): String {
                        if (index == 1) throw MailCoreException.NotFound()
                        return baseGateway.saveAttachment(emailId, index, directory)
                    }

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> =
                        indices.map { index ->
                            if (index == 1) {
                                SavedAttachmentResult(index = index, error = "not found")
                            } else {
                                SavedAttachmentResult(
                                    index = index,
                                    path = baseGateway.saveAttachment(emailId, index, directory),
                                )
                            }
                        }
                }
            val cacheRoot = createTempDirectory("puremail-forward-partial-fail").toFile()
            try {
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(failingGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.FORWARD,
                                replyToEmailId = emailId,
                                threadId = "9904",
                                mailboxId = "11",
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = cacheRoot,
                    )
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(ComposeStatus.Editing, state.status)
                assertEquals(listOf("ok-invoice.pdf"), state.attachments.map { it.filename })
                assertNotNull(state.error)
                assertEquals(R.string.compose_error_forward_attachment_failed_one, state.errorResId)
                assertNull(state.errorArg)
            } finally {
                cacheRoot.deleteRecursively()
            }
        }

    @Test
    fun `addAttachments rejects single oversized file, deletes temp file, and sets inline error`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            // 1. Pre-rejected by picker (e.g. OpenableColumns.SIZE > 25 MiB)
            vm.addAttachments(
                newAttachments = emptyList(),
                oversizedFilenames = listOf("product_demo_4k.mov"),
            )
            assertTrue(
                vm.uiState.value.attachments
                    .isEmpty(),
            )
            assertEquals(0L, vm.uiState.value.totalAttachmentBytes)
            assertEquals(R.string.compose_error_attachment_too_large, vm.uiState.value.errorResId)
            assertEquals("product_demo_4k.mov", vm.uiState.value.errorArg)

            // 2. Rejected by ViewModel size check — temp file must be deleted
            val tempOversized = File.createTempFile("puremail_oversized_", ".bin")
            try {
                val oversizedAttachment = OutgoingAttachment(tempOversized.absolutePath, "huge.bin", "application/octet-stream")
                vm.addAttachments(
                    newAttachments = listOf(oversizedAttachment),
                    knownSizes = mapOf(oversizedAttachment.path to MAX_COMPOSE_ATTACHMENT_BYTES + 1L),
                )
                runCurrent()
                assertTrue(
                    vm.uiState.value.attachments
                        .isEmpty(),
                )
                assertFalse(tempOversized.exists())
                assertEquals(R.string.compose_error_attachment_too_large, vm.uiState.value.errorResId)
                assertEquals("huge.bin", vm.uiState.value.errorArg)
            } finally {
                tempOversized.delete()
            }
        }

    @Test
    fun `addAttachments enforces cumulative 25 MiB limit for mixed batch and recalculates on removal`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            val fileA = File.createTempFile("puremail_a_", ".pdf")
            val fileB = File.createTempFile("puremail_b_", ".png")
            val fileC = File.createTempFile("puremail_c_", ".mov")
            try {
                val attA = OutgoingAttachment(fileA.absolutePath, "Q4_Pitch_Deck.pdf", "application/pdf")
                val attB = OutgoingAttachment(fileB.absolutePath, "hero_shot.png", "image/png")
                val attC = OutgoingAttachment(fileC.absolutePath, "product_demo_4k.mov", "video/quicktime")

                val sizeA = 13_200_000L
                val sizeB = 6_100_000L
                val sizeC = 8_000_000L // 13.2M + 6.1M + 8.0M > 25 MiB

                vm.addAttachments(
                    newAttachments = listOf(attA, attB, attC),
                    knownSizes =
                        mapOf(
                            attA.path to sizeA,
                            attB.path to sizeB,
                            attC.path to sizeC,
                        ),
                )
                runCurrent()

                val afterAdd = vm.uiState.value
                assertEquals(listOf(attA, attB), afterAdd.attachments)
                assertEquals(sizeA, afterAdd.attachmentSizes[attA.path])
                assertEquals(sizeB, afterAdd.attachmentSizes[attB.path])
                assertEquals(sizeA + sizeB, afterAdd.totalAttachmentBytes)
                assertFalse(afterAdd.isAttachmentsOverLimit)
                assertFalse("Rejected temp file should be deleted", fileC.exists())
                assertTrue("Accepted temp files should remain", fileA.exists() && fileB.exists())
                assertEquals(R.string.compose_error_attachment_too_large, afterAdd.errorResId)
                assertEquals("product_demo_4k.mov", afterAdd.errorArg)

                // Removing an attachment recalculates totalAttachmentBytes and clears the limit error
                vm.removeAttachment(attA.path)
                val afterRemove = vm.uiState.value
                assertEquals(listOf(attB), afterRemove.attachments)
                assertEquals(sizeB, afterRemove.totalAttachmentBytes)
                assertNull(afterRemove.attachmentSizes[attA.path])
                assertNull(afterRemove.errorResId)
                assertNull(afterRemove.error)
            } finally {
                fileA.delete()
                fileB.delete()
                fileC.delete()
            }
        }

    @Test
    fun `oversized shared intent displays sizes, warns immediately, and blocks send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val tempDir = File(System.getProperty("java.io.tmpdir"), "puremail-test-${System.nanoTime()}").apply { mkdirs() }
            val file1 = File(tempDir, "part1.bin")
            val file2 = File(tempDir, "part2.bin")
            try {
                java.io.RandomAccessFile(file1, "rw").use { it.setLength(14_000_000L) }
                java.io.RandomAccessFile(file2, "rw").use { it.setLength(14_000_000L) }

                val att1 = OutgoingAttachment(file1.absolutePath, "part1.bin", "application/octet-stream")
                val att2 = OutgoingAttachment(file2.absolutePath, "part2.bin", "application/octet-stream")

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                prefillTo = listOf("alice@example.com"),
                                prefillSubject = "Large share",
                                sharedAttachments = listOf(att1, att2),
                            ),
                        savedStateHandle = SavedStateHandle(),
                    )
                advanceUntilIdle()

                val initialState = vm.uiState.value
                assertEquals(28_000_000L, initialState.totalAttachmentBytes)
                assertTrue(initialState.isAttachmentsOverLimit)
                assertEquals(R.string.error_attachments_too_large, initialState.errorResId)

                // Even after dismissing the banner, send() must immediately reject with the 25 MB limit error
                vm.clearError()
                assertNull(vm.uiState.value.errorResId)

                vm.send()
                advanceUntilIdle()

                assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
                assertEquals(0, gateway.sentDrafts.size)
                assertEquals(R.string.error_attachments_too_large, vm.uiState.value.errorResId)

                // Removing one file brings total under 25 MiB and allows send
                vm.removeAttachment(att2.path)
                assertEquals(14_000_000L, vm.uiState.value.totalAttachmentBytes)
                assertFalse(vm.uiState.value.isAttachmentsOverLimit)
                assertNull(vm.uiState.value.errorResId)

                vm.send()
                advanceUntilIdle()
                assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
                assertEquals(1, gateway.sentDrafts.size)
            } finally {
                file1.delete()
                file2.delete()
                tempDir.delete()
            }
        }

    @Test
    fun `addAttachments surfaces error for unreadable files`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.addAttachments(
                newAttachments = emptyList(),
                unreadableFilenames = listOf("secret.pdf"),
            )
            assertEquals(R.string.compose_error_attachment_unreadable, vm.uiState.value.errorResId)
            assertEquals("secret.pdf", vm.uiState.value.errorArg)
        }

    @Test
    fun `typing pending recipient without delimiter marks unsaved, clears saved badge, autosaves, and commits on close`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            // First type a valid recipient without delimiter -> should mark unsaved & schedule autosave.
            vm.updateRecipientInput(RecipientField.TO, "alice@example.com")
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertEquals(DraftSaveStatus.IDLE, vm.uiState.value.draftSaveStatus)
            assertEquals("alice@example.com", vm.uiState.value.toInput)

            // Autosave fires, commits alice@example.com, and saves to server.
            advanceTimeBy(600L)
            advanceUntilIdle()
            assertEquals(1, gateway.savedDrafts.size)
            assertEquals(
                listOf("alice@example.com"),
                gateway.savedDrafts
                    .first()
                    .to
                    .map { it.email },
            )
            assertEquals(
                listOf("alice@example.com"),
                vm.uiState.value.to
                    .map { it.email },
            )
            assertEquals("", vm.uiState.value.toInput)
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            assertFalse(vm.uiState.value.hasUnsavedChanges)

            // Now type another valid recipient in CC without delimiter -> clears SAVED status and marks unsaved.
            vm.updateRecipientInput(RecipientField.CC, "bob@example.com")
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertEquals(DraftSaveStatus.IDLE, vm.uiState.value.draftSaveStatus)

            // Closing immediately commits bob@example.com and saves before returning ReadyToClose.
            val closeResult = vm.prepareToClose()
            assertEquals(ComposeCloseResult.ReadyToClose, closeResult)
            assertEquals(2, gateway.savedDrafts.size)
            assertEquals(
                listOf("bob@example.com"),
                gateway.savedDrafts
                    .last()
                    .cc
                    .map { it.email },
            )
            assertEquals(
                listOf("bob@example.com"),
                vm.uiState.value.cc
                    .map { it.email },
            )
            assertEquals("", vm.uiState.value.ccInput)
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
        }

    @Test
    fun `server saveDraft failure writes durable local fallback draft and sets SAVED_LOCALLY`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val offlineGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveDraft(draft: Draft): Unit = throw MailCoreException.Network("Offline")
                }
            val dir = createTempDirectory("compose-fallback-test").toFile()
            try {
                val fileStore = FileLocalDraftFallbackStore(dir)
                val settings = InMemorySettingsRepository()
                val repo =
                    MailRepository(
                        gateway = offlineGateway,
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        localDraftFallbackStore = fileStore,
                    )
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                vm.updateRecipientInput(RecipientField.TO, "offline@example.com")
                vm.updateSubject("Offline note")
                vm.updateBody("Saved while offline")

                val closeResult = vm.prepareToClose()
                assertEquals(ComposeCloseResult.ReadyToClose, closeResult)
                assertEquals(DraftSaveStatus.SAVED_LOCALLY, vm.uiState.value.draftSaveStatus)
                assertFalse(vm.uiState.value.hasUnsavedChanges)
                assertEquals(1, repo.localFallbackDrafts.value.size)

                // Verify persistence across a fresh store instance reading from disk.
                val reloaded = FileLocalDraftFallbackStore(dir).load()
                assertEquals(1, reloaded.size)
                assertEquals("Offline note", reloaded.first().subject)
                assertEquals("Saved while offline", reloaded.first().body)
                assertEquals(listOf("offline@example.com"), reloaded.first().to.map { it.email })
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `prepareToClose blocks with PERSISTENCE_FAILED when both server and local fallback fail`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val offlineGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveDraft(draft: Draft): Unit = throw MailCoreException.Network("Offline")
                }
            val brokenStore =
                object : LocalDraftFallbackStore {
                    override val drafts = kotlinx.coroutines.flow.MutableStateFlow<List<LocalFallbackDraft>>(emptyList())

                    override suspend fun load(): List<LocalFallbackDraft> = emptyList()

                    override suspend fun upsert(draft: LocalFallbackDraft): Unit = throw java.io.IOException("Disk full")

                    override suspend fun removeById(id: String) = Unit

                    override suspend fun removeMatching(
                        localDraftId: String?,
                        accountId: String?,
                        draftEmailId: String?,
                    ) = Unit
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = offlineGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    localDraftFallbackStore = brokenStore,
                )
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()

            vm.updateSubject("Will fail everywhere")
            vm.updateBody("Cannot persist")

            val closeResult = vm.prepareToClose()
            assertTrue(closeResult is ComposeCloseResult.Blocked)
            assertEquals(
                ComposeCloseBlockReason.PERSISTENCE_FAILED,
                (closeResult as ComposeCloseResult.Blocked).reason,
            )
            assertTrue(vm.uiState.value.draftSaveStatus != DraftSaveStatus.SAVED_LOCALLY)
        }

    @Test
    fun `invalid pending recipient blocks close while committing valid ones and allows save without invalid`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@ex")
            vm.updateRecipientInput(RecipientField.CC, "valid@example.com")
            vm.updateSubject("Partial recipient")

            val firstClose = vm.prepareToClose()
            assertTrue(firstClose is ComposeCloseResult.Blocked)
            val blocked = firstClose as ComposeCloseResult.Blocked
            assertEquals(ComposeCloseBlockReason.INVALID_PENDING_RECIPIENT, blocked.reason)
            assertEquals(listOf("alice@ex"), blocked.invalidRecipients)
            // Valid CC was committed, invalid TO was left untouched.
            assertEquals(
                listOf("valid@example.com"),
                vm.uiState.value.cc
                    .map { it.email },
            )
            assertEquals("alice@ex", vm.uiState.value.toInput)
            assertTrue(
                vm.uiState.value.to
                    .isEmpty(),
            )

            // User chooses "Save without it" -> drops invalid pending token, saves, and closes.
            val secondClose = vm.prepareToClose(discardInvalidPendingRecipients = true)
            assertEquals(ComposeCloseResult.ReadyToClose, secondClose)
            assertEquals("", vm.uiState.value.toInput)
            assertEquals(1, gateway.savedDrafts.size)
            assertEquals(
                listOf("valid@example.com"),
                gateway.savedDrafts
                    .first()
                    .cc
                    .map { it.email },
            )
        }

    @Test
    fun `discarding or sending a draft removes matching local fallback entry`() =
        runTest(testDispatcher) {
            var failSaves = true
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val flakyGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveDraft(draft: Draft) {
                        if (failSaves) throw MailCoreException.Network("Offline")
                        baseGateway.saveDraft(draft)
                    }
                }
            val store = InMemoryLocalDraftFallbackStore()
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    localDraftFallbackStore = store,
                )
            repo.boot()
            advanceUntilIdle()

            // 1. Discard removes local fallback draft.
            val vm1 = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle(), autosaveDebounceMs = 200L)
            advanceUntilIdle()
            vm1.updateSubject("Discard me")
            advanceTimeBy(300L)
            advanceUntilIdle()
            assertEquals(1, repo.localFallbackDrafts.value.size)

            vm1.discardDraft()
            advanceUntilIdle()
            assertTrue(repo.localFallbackDrafts.value.isEmpty())

            // 2. Send removes local fallback draft.
            val vm2 = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle(), autosaveDebounceMs = 200L)
            advanceUntilIdle()
            vm2.updateRecipientInput(RecipientField.TO, "dest@example.com")
            vm2.updateSubject("Send me")
            advanceTimeBy(300L)
            advanceUntilIdle()
            assertEquals(1, repo.localFallbackDrafts.value.size)

            failSaves = false
            vm2.send()
            advanceUntilIdle()
            assertEquals(ComposeStatus.Queued, vm2.uiState.value.status)
            assertTrue(repo.localFallbackDrafts.value.isEmpty())
        }

    @Test
    fun `reopening local fallback draft via initialParams and resumeLocalFallbackDraft restores state`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val offlineGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveDraft(draft: Draft): Unit = throw MailCoreException.Network("Offline")
                }
            val store = InMemoryLocalDraftFallbackStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = offlineGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    localDraftFallbackStore = store,
                )
            repo.boot()
            advanceUntilIdle()

            val initialVm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle(), autosaveDebounceMs = 200L)
            advanceUntilIdle()
            initialVm.updateRecipientInput(RecipientField.TO, "team@example.com")
            initialVm.updateSubject("Recoverable Draft")
            initialVm.updateBody("Important body text")
            advanceTimeBy(300L)
            advanceUntilIdle()

            val savedLocal = repo.localFallbackDrafts.value.single()

            // 1. Reopen directly via ComposeInitialParams.localDraftId (e.g. from Drafts mailbox).
            val reopenedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            accountId = savedLocal.accountId,
                            localDraftId = savedLocal.id,
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()
            assertEquals(savedLocal.id, reopenedVm.uiState.value.localDraftId)
            assertEquals("Recoverable Draft", reopenedVm.uiState.value.subject)
            assertEquals("Important body text", reopenedVm.uiState.value.body)
            assertEquals(
                listOf("team@example.com"),
                reopenedVm.uiState.value.to
                    .map { it.email },
            )
            assertEquals(DraftSaveStatus.SAVED_LOCALLY, reopenedVm.uiState.value.draftSaveStatus)

            // 2. Resume from a fresh Compose screen via resumeLocalFallbackDraft.
            val freshVm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()
            freshVm.resumeLocalFallbackDraft(savedLocal.id)
            advanceUntilIdle()
            assertEquals(savedLocal.id, freshVm.uiState.value.localDraftId)
            assertEquals("Recoverable Draft", freshVm.uiState.value.subject)
            assertEquals("Important body text", freshVm.uiState.value.body)
            assertEquals(
                listOf("team@example.com"),
                freshVm.uiState.value.to
                    .map { it.email },
            )
        }

    @Test
    fun `process death in NEW mode restores local staged attachments and preserves them on autosave and send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-new-process-death").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val stagedFile = File(pickedDir, "proposal.pdf").apply { writeBytes(ByteArray(2048) { 1 }) }
                val att = OutgoingAttachment(stagedFile.absolutePath, "proposal.pdf", "application/pdf")

                val handle = SavedStateHandle()
                val firstVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                firstVm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
                firstVm.updateSubject("Project proposal")
                firstVm.updateBody("See attached PDF.")
                firstVm.addAttachments(listOf(att))
                runCurrent()
                assertTrue(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))

                // Simulate process death BEFORE first autosave completes.
                firstVm.viewModelScope.cancel()
                val recoveredVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                val recovered = recoveredVm.uiState.value
                assertEquals(listOf(att), recovered.attachments)
                assertEquals(2048L, recovered.attachmentSizes[att.path])
                assertFalse(recovered.isAutosaveBlockedByMissingAttachments)
                assertNull(recovered.error)

                // Autosave fires with the restored attachment intact.
                assertEquals(1, gateway.savedDrafts.size)
                assertEquals(listOf(att), gateway.savedDrafts.last().attachments)

                // Sending preserves the attachment, clears SavedStateHandle, and deletes staged file.
                recoveredVm.send()
                advanceUntilIdle()
                assertEquals(ComposeStatus.Queued, recoveredVm.uiState.value.status)
                assertEquals(1, gateway.sentDrafts.size)
                assertEquals(listOf(att), gateway.sentDrafts.first().attachments)
                assertFalse(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))
                assertFalse(stagedFile.exists())
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `process death in REPLY mode restores staged attachments alongside reply metadata`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-reply-process-death").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val stagedFile = File(pickedDir, "notes.txt").apply { writeText("reply attachment") }
                val att = OutgoingAttachment(stagedFile.absolutePath, "notes.txt", "text/plain")

                val handle = SavedStateHandle()
                val firstVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.REPLY,
                                replyToEmailId = "105",
                                threadId = "204",
                                mailboxId = "11",
                            ),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                firstVm.updateBody("Replying with notes attached.")
                firstVm.addAttachments(listOf(att))
                runCurrent()
                firstVm.viewModelScope.cancel()

                val recoveredVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.REPLY,
                                replyToEmailId = "105",
                                threadId = "204",
                                mailboxId = "11",
                            ),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                val recovered = recoveredVm.uiState.value
                assertEquals("105", recovered.inReplyToEmailId)
                assertEquals(listOf(att), recovered.attachments)
                assertEquals(1, gateway.savedDrafts.size)
                assertEquals(listOf(att), gateway.savedDrafts.last().attachments)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `process death in EDIT_DRAFT mode re-extracts server draft attachments when staged files are deleted before resume`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-edit-draft-process-death").toFile()
            try {
                val draftsMailbox = gateway.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
                val initialAttachment = OutgoingAttachment("/tmp/server-copy.pdf", "server-copy.pdf", "application/pdf")
                gateway.saveDraft(
                    Draft(
                        accountId = "acc-1",
                        to = listOf(Address("Maya", "maya@design.studio")),
                        subject = "Draft with attachment",
                        bodyText = "Initial server body",
                        attachments = listOf(initialAttachment),
                    ),
                )
                val draftThread =
                    gateway
                        .listThreads(
                            scope =
                                top.xihale.puremail.core.ThreadScope
                                    .Mailbox(draftsMailbox.id),
                        ).threads
                        .first()
                val savedDraftId = draftThread.latest.id
                val initialSavedCount = gateway.savedDrafts.size

                val handle = SavedStateHandle()
                val firstVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = savedDraftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                assertEquals(
                    listOf("server-copy.pdf"),
                    firstVm.uiState.value.attachments
                        .map { it.filename },
                )
                firstVm.updateBody("Edited body before process death")

                // Wipe all staged files on disk before simulating process death.
                firstVm.viewModelScope.cancel()
                stagingRoot.listFiles()?.forEach { it.deleteRecursively() }

                val recoveredVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = savedDraftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                val recovered = recoveredVm.uiState.value
                assertEquals("Edited body before process death", recovered.body)
                assertEquals(listOf("server-copy.pdf"), recovered.attachments.map { it.filename })
                assertFalse(recovered.isAutosaveBlockedByMissingAttachments)
                assertNull(recovered.error)

                // Autosave ran only after re-extracting and preserved the attachment instead of wiping it.
                assertEquals(initialSavedCount + 1, gateway.savedDrafts.size)
                assertEquals(
                    listOf("server-copy.pdf"),
                    gateway.savedDrafts
                        .last()
                        .attachments
                        .map { it.filename },
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `process death with missing local-only attachment blocks autosave and surfaces error until re-attached`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-missing-local").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val localFile = File(pickedDir, "local-only.pdf").apply { writeBytes(ByteArray(512)) }
                val localAtt = OutgoingAttachment(localFile.absolutePath, "local-only.pdf", "application/pdf")

                val handle = SavedStateHandle()
                val firstVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                // First autosave creates a server draft without the local-only file.
                firstVm.updateSubject("Important draft")
                firstVm.updateBody("Draft text")
                advanceTimeBy(600L)
                advanceUntilIdle()
                assertEquals(1, gateway.savedDrafts.size)
                val draftId = firstVm.uiState.value.draftEmailId
                assertNotNull(draftId)

                // User attaches a local-only file and process dies before autosave runs, and the file vanishes.
                firstVm.addAttachments(listOf(localAtt))
                runCurrent()
                firstVm.viewModelScope.cancel()
                assertTrue(localFile.delete())

                val recoveredVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceTimeBy(2_000L)
                advanceUntilIdle()

                val recovered = recoveredVm.uiState.value
                assertTrue(recovered.isAutosaveBlockedByMissingAttachments)
                assertEquals(listOf("local-only.pdf"), recovered.missingAttachmentNames)
                assertEquals(R.string.compose_error_missing_attachment_restored, recovered.errorResId)
                assertEquals("local-only.pdf", recovered.errorArg)
                assertEquals(DraftSaveStatus.SAVED_LOCALLY, recovered.draftSaveStatus)
                // Autosave MUST NOT have overwritten the server draft.
                assertEquals(1, gateway.savedDrafts.size)

                // Even after dismissing the banner, editing text, and onScreenStop(), autosave stays blocked.
                recoveredVm.clearError()
                recoveredVm.updateBody("More edits while missing file")
                recoveredVm.onScreenStop()
                advanceTimeBy(2_000L)
                advanceUntilIdle()
                assertEquals(1, gateway.savedDrafts.size)
                assertTrue(recoveredVm.uiState.value.isAutosaveBlockedByMissingAttachments)

                // Re-attaching a file unblocks autosave and saves cleanly.
                val replacementFile = File(pickedDir, "local-only-v2.pdf").apply { writeBytes(ByteArray(1024)) }
                val replacementAtt = OutgoingAttachment(replacementFile.absolutePath, "local-only-v2.pdf", "application/pdf")
                recoveredVm.addAttachments(listOf(replacementAtt))
                advanceTimeBy(600L)
                advanceUntilIdle()

                assertFalse(recoveredVm.uiState.value.isAutosaveBlockedByMissingAttachments)
                assertEquals(2, gateway.savedDrafts.size)
                assertEquals(listOf(replacementAtt), gateway.savedDrafts.last().attachments)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `discardDraft clears attachment metadata in SavedStateHandle and deletes staged files`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-discard-cleanup").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val stagedFile = File(pickedDir, "discard-me.pdf").apply { writeBytes(ByteArray(256)) }
                val att = OutgoingAttachment(stagedFile.absolutePath, "discard-me.pdf", "application/pdf")

                val handle = SavedStateHandle()
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 300L,
                    )
                advanceUntilIdle()

                vm.updateSubject("Throwaway with attachment")
                vm.addAttachments(listOf(att))
                advanceTimeBy(400L)
                advanceUntilIdle()
                assertTrue(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))
                assertTrue(stagedFile.exists())

                vm.discardDraft()
                advanceUntilIdle()

                assertEquals(ComposeStatus.Discarded, vm.uiState.value.status)
                assertFalse(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))
                assertFalse(stagedFile.exists())
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `sendWithUndo keeps staged files during undo hold and deletes them after commit`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 5))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("puremail-undo-send-cleanup").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val stagedFile = File(pickedDir, "invoice.pdf").apply { writeBytes(ByteArray(1024)) }
                val att = OutgoingAttachment(stagedFile.absolutePath, "invoice.pdf", "application/pdf")

                val handle = SavedStateHandle()
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = handle,
                        attachmentCacheDir = stagingRoot,
                    )
                advanceUntilIdle()

                vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
                vm.updateSubject("Invoice")
                vm.addAttachments(listOf(att))

                vm.send()
                runCurrent()
                // During the 5s undo hold window, the staged file must remain on disk in case user taps Undo.
                assertTrue(stagedFile.exists())
                assertFalse(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))

                // Once the undo hold expires and send commits, the staged file is deleted.
                advanceTimeBy(5_001L)
                advanceUntilIdle()
                assertEquals(1, gateway.sentDrafts.size)
                assertFalse(stagedFile.exists())
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `undo during send hold preserves autosaved draftEmailId across reopen and subsequent send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 10))
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            var reopenedParams: ComposeInitialParams? = null
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    onUndoSend = { reopenedParams = it },
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
            vm.updateSubject("Draft with undo")
            vm.updateBody("Autosaved body")
            advanceTimeBy(600L)
            advanceUntilIdle()

            val savedDraftId = vm.uiState.value.draftEmailId
            assertNotNull(savedDraftId)

            // Edit without waiting for another autosave, then send and undo.
            vm.updateBody("Autosaved body + unsaved edit")
            vm.send()
            runCurrent()

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertEquals(0, gateway.sentDrafts.size)
            assertTrue(undoManager.undo())
            runCurrent()

            val restored = reopenedParams
            assertNotNull(restored)
            assertEquals(savedDraftId, restored!!.draftEmailId)
            assertEquals("Autosaved body + unsaved edit", restored.prefillBody)
            assertTrue(restored.restoreExactPrefill)

            val restoredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = restored,
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            assertEquals(savedDraftId, restoredVm.uiState.value.draftEmailId)
            assertEquals("Autosaved body + unsaved edit", restoredVm.uiState.value.body)
            assertEquals(DraftSaveStatus.IDLE, restoredVm.uiState.value.draftSaveStatus)
            assertTrue(restoredVm.uiState.value.hasUnsavedChanges)

            restoredVm.send()
            advanceTimeBy(11_000L)
            advanceUntilIdle()

            assertEquals(1, gateway.sentDrafts.size)
            assertEquals(savedDraftId, gateway.sentDrafts.single().draftEmailId)
        }

    @Test
    fun `undo during send hold on editDraft preserves unsaved edits without reloading server draft`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 10,
                        signatures = mapOf("acc-1" to "Cheers,\nAlex"),
                        sentFromFooter = true,
                    ),
                )
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val draftsMailbox = gateway.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            gateway.saveDraft(
                Draft(
                    accountId = "acc-1",
                    to = listOf(Address("Maya", "maya@design.studio")),
                    subject = "Server draft subject",
                    bodyText = "Server draft body",
                ),
            )
            val draftThread =
                gateway
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox(draftsMailbox.id),
                    ).threads
                    .first()
            val savedDraftId = draftThread.latest.id

            var reopenedParams: ComposeInitialParams? = null
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            accountId = "acc-1",
                            draftEmailId = savedDraftId,
                            threadId = draftThread.threadId,
                            mailboxId = draftsMailbox.id,
                        ),
                    savedStateHandle = SavedStateHandle(),
                    onUndoSend = { reopenedParams = it },
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)

            // Make unsaved edits on top of the saved draft, then send and undo.
            vm.updateSubject("Unsaved edited subject")
            vm.updateBody("Unsaved edited body")
            vm.send()
            runCurrent()

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertTrue(undoManager.undo())
            runCurrent()

            val restored = reopenedParams
            assertNotNull(restored)
            assertEquals(ComposeMode.EDIT_DRAFT, restored!!.mode)
            assertEquals(savedDraftId, restored.draftEmailId)
            assertEquals("Unsaved edited subject", restored.prefillSubject)
            assertEquals("Unsaved edited body", restored.prefillBody)
            assertTrue(restored.restoreExactPrefill)

            val restoredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = restored,
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val restoredState = restoredVm.uiState.value
            assertEquals(ComposeMode.EDIT_DRAFT, restoredState.mode)
            assertEquals(savedDraftId, restoredState.draftEmailId)
            assertEquals("Unsaved edited subject", restoredState.subject)
            assertEquals("Unsaved edited body", restoredState.body)
            assertEquals(DraftSaveStatus.IDLE, restoredState.draftSaveStatus)
            assertTrue(restoredState.hasUnsavedChanges)
            assertEquals("", restoredState.signature)
            assertFalse(restoredState.includeSentFromFooter)

            // Saving the restored draft replaces the original draftEmailId.
            restoredVm.saveDraft()
            advanceUntilIdle()
            assertEquals(savedDraftId, gateway.savedDrafts.last().draftEmailId)
        }

    @Test
    fun `delayed send serializes behind in-flight autosave under saveMutex`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val saveStarted = CompletableDeferred<Unit>()
            val allowSaveEmit = CompletableDeferred<Unit>()
            val finishSave = CompletableDeferred<Unit>()
            val blockingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun saveDraft(draft: Draft) {
                        saveStarted.complete(Unit)
                        allowSaveEmit.await()
                        delegate.saveDraft(draft)
                        finishSave.await()
                    }
                }
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 10))
            val undoManager = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = blockingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            advanceUntilIdle()

            var reopenedParams: ComposeInitialParams? = null
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    onUndoSend = { reopenedParams = it },
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
            vm.updateSubject("Racing autosave")
            vm.updateBody("Draft body in flight")

            // Trigger an autosave that holds saveMutex while suspended inside saveDraft.
            vm.onScreenStop()
            runCurrent()
            assertTrue(saveStarted.isCompleted)
            assertNull(vm.uiState.value.draftEmailId)

            // Trigger delayed send while autosave is still holding saveMutex and draftEmailId is still null.
            vm.send()
            runCurrent()

            // sendWithUndo must wait for saveMutex instead of enqueuing while autosave is in flight.
            assertEquals(ComposeStatus.Sending, vm.uiState.value.status)
            assertNull(undoManager.activeEntry.value)
            assertEquals(0, delegate.sentDrafts.size)

            // Let saveDraft persist and emit DraftSaved while saveMutex is still held.
            allowSaveEmit.complete(Unit)
            runCurrent()

            val draftsMailbox = delegate.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val autosavedDraftId =
                delegate
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox(draftsMailbox.id),
                    ).threads
                    .first()
                    .latest.id
            assertEquals(autosavedDraftId, vm.uiState.value.draftEmailId)
            assertNull(undoManager.activeEntry.value)

            // Release saveMutex so delayed send runs and reads the updated _uiState.value inside the lock.
            finishSave.complete(Unit)
            runCurrent()

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertNotNull(undoManager.activeEntry.value)
            assertEquals(1, delegate.savedDrafts.size)

            // Undo should receive the draftEmailId assigned by the in-flight autosave.
            assertTrue(undoManager.undo())
            runCurrent()
            assertEquals(autosavedDraftId, reopenedParams?.draftEmailId)
        }

    @Test
    fun `EDIT_DRAFT failed attachment extraction warns user blocks autosave and unblocks after retry succeeds`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val draftsMailbox = delegate.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val stagingRoot = createTempDirectory("puremail-edit-draft-guard").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val fileA = File(pickedDir, "report.pdf").apply { writeBytes(ByteArray(256)) }
                val fileB = File(pickedDir, "slides.pdf").apply { writeBytes(ByteArray(512)) }
                delegate.saveDraft(
                    Draft(
                        accountId = "acc-1",
                        to = listOf(Address(null, "alice@example.com")),
                        cc = emptyList(),
                        bcc = emptyList(),
                        subject = "Quarterly deck",
                        bodyText = "Initial draft body",
                        bodyHtml = null,
                        inReplyToEmailId = null,
                        draftEmailId = null,
                        attachments =
                            listOf(
                                OutgoingAttachment(fileA.absolutePath, "report.pdf", "application/pdf"),
                                OutgoingAttachment(fileB.absolutePath, "slides.pdf", "application/pdf"),
                            ),
                    ),
                )
                val draftThread =
                    delegate
                        .listThreads(
                            scope =
                                top.xihale.puremail.core.ThreadScope
                                    .Mailbox(draftsMailbox.id),
                        ).threads
                        .first()
                val draftId = draftThread.latest.id

                var failSecondAttachment = true
                val flakyGateway =
                    object : MailCoreGateway by delegate {
                        override suspend fun saveAttachment(
                            emailId: String,
                            index: Int,
                            directory: String,
                        ): String {
                            if (emailId == draftId && index == 1 && failSecondAttachment) {
                                throw MailCoreException.Network("Timeout downloading attachment")
                            }
                            return delegate.saveAttachment(emailId, index, directory)
                        }

                        override suspend fun saveAttachments(
                            emailId: String,
                            indices: List<Int>,
                            directory: String,
                        ): List<SavedAttachmentResult> =
                            indices.map { index ->
                                if (emailId == draftId && index == 1 && failSecondAttachment) {
                                    SavedAttachmentResult(index = index, error = "Timeout downloading attachment")
                                } else {
                                    SavedAttachmentResult(
                                        index = index,
                                        path = delegate.saveAttachment(emailId, index, directory),
                                    )
                                }
                            }
                    }

                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(flakyGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()
                val initialSavedCount = delegate.savedDrafts.size

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = draftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                val loaded = vm.uiState.value
                assertTrue(loaded.isAutosaveBlockedByMissingAttachments)
                assertTrue(loaded.canRetryDraftAttachments)
                assertEquals(listOf("report.pdf"), loaded.attachments.map { it.filename })
                assertEquals(listOf("slides.pdf"), loaded.missingAttachmentNames)
                assertEquals(R.string.compose_error_draft_attachment_failed_one, loaded.errorResId)

                // User can still edit text, while autosave and prepareToClose must NOT overwrite the server draft.
                vm.updateBody("Edited body while offline")
                advanceTimeBy(2_000L)
                advanceUntilIdle()
                assertEquals("Edited body while offline", vm.uiState.value.body)
                assertEquals(R.string.compose_error_draft_attachment_failed_one, vm.uiState.value.errorResId)
                assertEquals(initialSavedCount, delegate.savedDrafts.size)

                val closeResult = vm.prepareToClose()
                assertEquals(ComposeCloseResult.ReadyToClose, closeResult)
                assertEquals(initialSavedCount, delegate.savedDrafts.size)
                assertEquals(1, repo.localFallbackDrafts.value.size)

                // Retry extraction now that network is restored: recovers slides.pdf, clears guard, and saves to server.
                failSecondAttachment = false
                vm.updateBody("Edited body after reconnect")
                vm.retryDraftAttachmentExtraction()
                advanceTimeBy(1_000L)
                advanceUntilIdle()

                val afterRetry = vm.uiState.value
                assertFalse(afterRetry.isAutosaveBlockedByMissingAttachments)
                assertNull(afterRetry.error)
                assertNull(afterRetry.errorResId)
                assertEquals(listOf("report.pdf", "slides.pdf"), afterRetry.attachments.map { it.filename })
                assertEquals(initialSavedCount + 1, delegate.savedDrafts.size)
                assertEquals(
                    listOf("report.pdf", "slides.pdf"),
                    delegate.savedDrafts
                        .last()
                        .attachments
                        .map { it.filename },
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `EDIT_DRAFT dismissMissingAttachmentsGuard explicitly unblocks autosave`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val draftsMailbox = delegate.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val stagingRoot = createTempDirectory("puremail-edit-draft-dismiss").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val fileA = File(pickedDir, "a.pdf").apply { writeBytes(ByteArray(128)) }
                val fileB = File(pickedDir, "b.pdf").apply { writeBytes(ByteArray(128)) }
                delegate.saveDraft(
                    Draft(
                        accountId = "acc-1",
                        to = listOf(Address(null, "bob@example.com")),
                        cc = emptyList(),
                        bcc = emptyList(),
                        subject = "Two attachments",
                        bodyText = "Body",
                        bodyHtml = null,
                        inReplyToEmailId = null,
                        draftEmailId = null,
                        attachments =
                            listOf(
                                OutgoingAttachment(fileA.absolutePath, "a.pdf", "application/pdf"),
                                OutgoingAttachment(fileB.absolutePath, "b.pdf", "application/pdf"),
                            ),
                    ),
                )
                val draftThread =
                    delegate
                        .listThreads(
                            scope =
                                top.xihale.puremail.core.ThreadScope
                                    .Mailbox(draftsMailbox.id),
                        ).threads
                        .first()
                val draftId = draftThread.latest.id

                val failingGateway =
                    object : MailCoreGateway by delegate {
                        override suspend fun saveAttachment(
                            emailId: String,
                            index: Int,
                            directory: String,
                        ): String {
                            if (emailId == draftId) {
                                throw MailCoreException.Network("Offline")
                            }
                            return delegate.saveAttachment(emailId, index, directory)
                        }

                        override suspend fun saveAttachments(
                            emailId: String,
                            indices: List<Int>,
                            directory: String,
                        ): List<SavedAttachmentResult> {
                            if (emailId == draftId) {
                                throw MailCoreException.Network("Offline")
                            }
                            return delegate.saveAttachments(emailId, indices, directory)
                        }
                    }

                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(failingGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()
                val initialSavedCount = delegate.savedDrafts.size

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = draftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                assertTrue(vm.uiState.value.isAutosaveBlockedByMissingAttachments)
                assertEquals(R.string.compose_error_draft_attachment_failed_many, vm.uiState.value.errorResId)
                assertEquals("2", vm.uiState.value.errorArg)

                vm.updateBody("Continue without attachments")
                advanceTimeBy(1_000L)
                advanceUntilIdle()
                assertEquals(initialSavedCount, delegate.savedDrafts.size)

                vm.dismissMissingAttachmentsGuard()
                advanceTimeBy(1_000L)
                advanceUntilIdle()

                assertFalse(vm.uiState.value.isAutosaveBlockedByMissingAttachments)
                assertNull(vm.uiState.value.errorResId)
                assertEquals(initialSavedCount + 1, delegate.savedDrafts.size)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `resuming LocalFallbackDraft verifies files on disk registers surviving paths and warns on missing files`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val stagingRoot = createTempDirectory("puremail-local-fallback-verify").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val survivingFile = File(pickedDir, "surviving.pdf").apply { writeBytes(ByteArray(320)) }
                val missingFile = File(pickedDir, "pruned.pdf")

                val fallbackStore =
                    InMemoryLocalDraftFallbackStore(
                        initialDrafts =
                            listOf(
                                LocalFallbackDraft(
                                    id = "local-1",
                                    accountId = "acc-1",
                                    subject = "Offline draft",
                                    body = "Saved offline",
                                    attachments =
                                        listOf(
                                            top.xihale.puremail.data.SerializableAttachment(
                                                path = survivingFile.absolutePath,
                                                filename = "surviving.pdf",
                                                mimeType = "application/pdf",
                                            ),
                                            top.xihale.puremail.data.SerializableAttachment(
                                                path = missingFile.absolutePath,
                                                filename = "pruned.pdf",
                                                mimeType = "application/pdf",
                                            ),
                                        ),
                                    mode = ComposeMode.NEW.name,
                                    updatedAtMs = 10_000L,
                                ),
                            ),
                    )
                val repo =
                    MailRepository(
                        gateway = gateway,
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        localDraftFallbackStore = fallbackStore,
                    )
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                accountId = "acc-1",
                                localDraftId = "local-1",
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(listOf("surviving.pdf"), state.attachments.map { it.filename })
                assertEquals(listOf("pruned.pdf"), state.missingAttachmentNames)
                assertTrue(state.isAutosaveBlockedByMissingAttachments)
                assertEquals(R.string.compose_error_missing_attachment_restored, state.errorResId)
                assertEquals("pruned.pdf", state.errorArg)
                assertTrue(survivingFile.canonicalPath in ComposeAttachmentStaging.activePaths())
                assertFalse(missingFile.canonicalPath in ComposeAttachmentStaging.activePaths())

                // Autosave stays paused while missing attachment warning is active.
                vm.updateBody("More edits")
                advanceTimeBy(1_500L)
                advanceUntilIdle()
                assertEquals(0, gateway.savedDrafts.size)

                vm.viewModelScope.cancel()
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `drainLocalFallbackDrafts on same account does not overwrite active compose draftEmailId`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val fallbackStore =
                InMemoryLocalDraftFallbackStore(
                    initialDrafts =
                        listOf(
                            LocalFallbackDraft(
                                id = "queued-old-draft",
                                accountId = "acc-1",
                                subject = "Older offline draft",
                                body = "Queued earlier",
                                mode = ComposeMode.NEW.name,
                                updatedAtMs = 5_000L,
                            ),
                        ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    localDraftFallbackStore = fallbackStore,
                )
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW, accountId = "acc-1"),
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 5_000L,
                )
            advanceUntilIdle()

            // Active compose session has its own draftEmailId (null before first save).
            assertNull(vm.uiState.value.draftEmailId)

            // Background sync drains an unrelated queued local draft on the same account.
            val drained = repo.drainLocalFallbackDrafts("acc-1")
            advanceUntilIdle()

            assertEquals(1, drained)
            assertNull(vm.uiState.value.draftEmailId)

            // Now save the active compose session — it should adopt its OWN draftEmailId.
            vm.updateSubject("Active compose subject")
            vm.updateBody("Active compose body")
            vm.saveDraft()
            advanceUntilIdle()

            val ownDraftId = vm.uiState.value.draftEmailId
            assertNotNull(ownDraftId)

            // Drain another queued draft on the same account — active session must retain its own draftEmailId.
            repo.saveLocalFallbackDraft(
                LocalFallbackDraft(
                    id = "queued-second-draft",
                    accountId = "acc-1",
                    subject = "Another offline draft",
                    body = "Another queued body",
                    mode = ComposeMode.NEW.name,
                    updatedAtMs = 6_000L,
                ),
            )
            val drainedSecond = repo.drainLocalFallbackDrafts("acc-1")
            advanceUntilIdle()

            assertEquals(1, drainedSecond)
            assertEquals(ownDraftId, vm.uiState.value.draftEmailId)
        }

    @Test
    fun `persistDraftSnapshotLocked clears localDraftId in live state and SavedStateHandle after server save succeeds`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val fallbackStore =
                InMemoryLocalDraftFallbackStore(
                    initialDrafts =
                        listOf(
                            LocalFallbackDraft(
                                id = "local-to-clear",
                                accountId = "acc-1",
                                subject = "Offline draft",
                                body = "Original offline body",
                                mode = ComposeMode.NEW.name,
                                updatedAtMs = 1_000L,
                            ),
                        ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    localDraftFallbackStore = fallbackStore,
                )
            repo.boot()
            advanceUntilIdle()

            val handle = SavedStateHandle()
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = "acc-1",
                            localDraftId = "local-to-clear",
                        ),
                    savedStateHandle = handle,
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            assertEquals("local-to-clear", vm.uiState.value.localDraftId)
            assertEquals("local-to-clear", handle.get<String>(ComposeViewModel.KEY_LOCAL_DRAFT_ID))

            vm.updateBody("Updated body to trigger server save")
            advanceTimeBy(600L)
            advanceUntilIdle()

            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            assertNull(vm.uiState.value.localDraftId)
            assertNull(handle.get<String>(ComposeViewModel.KEY_LOCAL_DRAFT_ID))
            assertTrue(repo.localFallbackDrafts.value.isEmpty())

            // Simulate process death with the same SavedStateHandle and original initialParams: localDraftId stays null.
            vm.viewModelScope.cancel()
            val restoredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = "acc-1",
                            localDraftId = "local-to-clear",
                        ),
                    savedStateHandle = handle,
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()
            assertNull(restoredVm.uiState.value.localDraftId)
        }

    @Test
    fun `reply and replyAll to HTML-only email quote stripped HTML with formatted timestamp and entity decoding`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val receivedAt = 1_765_850_000_000.0
            val emailId = "950"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-2",
                        threadId = "9950",
                        subject = "Q4 Design Review Notes",
                        from = listOf(Address("Maya Chen", "maya@studio.co")),
                        to = listOf(Address("Alex Mercer", "alex.mercer@soluce.io")),
                        cc = listOf(Address("Team", "eng@soluce.io")),
                        preview = "Hi Alex, here are the Q4 notes.",
                        receivedAt = receivedAt,
                    ),
                mailboxId = "11",
                body =
                    RenderedBody(
                        html =
                            "<style>p { color: #333; }</style>" +
                                "<script>console.log('ignore')</script>" +
                                "<p>Hi Alex, it&#39;s <b>ready</b>!</p>" +
                                "<p>Let&apos;s confirm<br/>before Thursday.</p>",
                        text = "",
                    ),
            )
            val settings = InMemorySettingsRepository(UserSettings(timeFormat = TimeFormatPreference.H24))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val expectedDate =
                formatFullDateTime(
                    receivedAt,
                    timeFormat = TimeFormatPreference.H24,
                    is24HourSystem = true,
                )
            val expectedQuote =
                "On $expectedDate, Maya Chen <maya@studio.co> wrote:\n" +
                    "> Hi Alex, it's ready!\n" +
                    "> \n" +
                    "> Let's confirm\n" +
                    "> before Thursday."

            val replyVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = emailId,
                            threadId = "9950",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()
            assertEquals(expectedQuote, replyVm.uiState.value.quotedText)

            val replyAllVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY_ALL,
                            replyToEmailId = emailId,
                            threadId = "9950",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()
            assertEquals(expectedQuote, replyAllVm.uiState.value.quotedText)
            assertEquals(
                listOf("eng@soluce.io"),
                replyAllVm.uiState.value.cc
                    .map { it.email },
            )
        }

    @Test
    fun `reply falls back to earlier message attribution when receivedAt is zero or non-finite`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val emailId = "951"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-1",
                        threadId = "9951",
                        subject = "No Timestamp",
                        from = listOf(Address("Maya Chen", "maya@studio.co")),
                        to = listOf(Address("Alex", "alex@openmailbox.dev")),
                        preview = "Plain fallback",
                        receivedAt = 0.0,
                    ),
                mailboxId = "1",
                body = RenderedBody(html = "<p>Hello from HTML</p>", text = ""),
            )
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = emailId,
                            threadId = "9951",
                            mailboxId = "1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            assertEquals(
                "On earlier message, Maya Chen <maya@studio.co> wrote:\n> Hello from HTML",
                vm.uiState.value.quotedText,
            )
        }

    @Test
    fun `editing and clearing quoted text marks unsaved changes and updates both plain and HTML payloads`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = "105",
                            threadId = "204",
                            mailboxId = "11",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            assertNotNull(vm.uiState.value.quotedText)
            assertFalse(vm.uiState.value.hasUnsavedChanges)

            // Inline edit of quoted text marks unsaved changes and persists in saved draft.
            vm.updateBody("Thanks **Samir**!")
            vm.updateQuotedText("> Trimmed quote line")
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertEquals("> Trimmed quote line", vm.uiState.value.quotedText)

            vm.saveDraft()
            advanceUntilIdle()
            val savedWithTrimmedQuote = gateway.savedDrafts.last()
            assertTrue(savedWithTrimmedQuote.bodyText.contains("> Trimmed quote line"))
            assertTrue(savedWithTrimmedQuote.bodyHtml.orEmpty().contains("<blockquote"))
            assertTrue(savedWithTrimmedQuote.bodyHtml.orEmpty().contains("&gt; Trimmed quote line"))

            // Clearing quoted text removes it from both bodyText and bodyHtml on send.
            vm.clearQuotedText()
            assertNull(vm.uiState.value.quotedText)
            assertTrue(vm.uiState.value.hasUnsavedChanges)

            vm.send()
            advanceUntilIdle()
            val sent = gateway.sentDrafts.last()
            assertFalse(sent.bodyText.contains("Trimmed quote line"))
            assertFalse(sent.bodyHtml.orEmpty().contains("<blockquote"))
        }

    @Test
    fun `rich-text reply draft save and EDIT_DRAFT reopen preserves formatting, signature, footer, and quote without duplication`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val replyTargetId = "952"
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = replyTargetId,
                        accountId = "acc-1",
                        threadId = "9952",
                        subject = "Q4 Design Review Notes",
                        from = listOf(Address("Maya Chen", "maya@studio.co")),
                        to = listOf(Address("Alex", "alex@openmailbox.dev")),
                        preview = "Hi Alex, here are the Q4 notes.",
                        receivedAt = 1_765_850_000_000.0,
                    ),
                mailboxId = "1",
                body = RenderedBody(html = "<p>Hi Alex, here are the Q4 notes.</p>", text = ""),
            )
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        signatures = mapOf("acc-1" to "Alex Rivera"),
                        sentFromFooter = true,
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val richMarkdown =
                "Thanks Maya — I reviewed the **updated slides** and added *two* notes:\n" +
                    "- Ship the mobile prototype on Friday\n" +
                    "- Share the [design specs](https://puremail.app/specs) with engineering"

            val initialVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = replyTargetId,
                            threadId = "9952",
                            mailboxId = "1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()
            val originalQuote = initialVm.uiState.value.quotedText
            assertNotNull(originalQuote)

            initialVm.updateBody(richMarkdown)
            initialVm.saveDraft()
            advanceUntilIdle()

            val draftsMailbox = gateway.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val savedDraftId =
                gateway
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox(draftsMailbox.id),
                    ).threads
                    .first()
                    .latest.id

            // Reopen the saved rich draft in EDIT_DRAFT mode.
            val reopenedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            accountId = "acc-1",
                            draftEmailId = savedDraftId,
                            threadId = "9952",
                            mailboxId = draftsMailbox.id,
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val reopened = reopenedVm.uiState.value
            assertEquals(richMarkdown, reopened.body)
            assertEquals("Alex Rivera", reopened.signature)
            assertTrue(reopened.includeSentFromFooter)
            assertEquals(originalQuote, reopened.quotedText)

            // Re-saving must not duplicate signature, footer, or quoted block.
            val firstSavedHtml = gateway.savedDrafts.last().bodyHtml
            reopenedVm.updateBody("$richMarkdown\n\nReady to ship.")
            reopenedVm.saveDraft()
            advanceUntilIdle()

            val resaved = gateway.savedDrafts.last()
            assertNotNull(firstSavedHtml)
            assertEquals(1, Regex("Alex Rivera").findAll(resaved.bodyText).count())
            assertEquals(1, Regex("Sent from PureMail").findAll(resaved.bodyText).count())
            assertEquals(1, Regex("<blockquote").findAll(resaved.bodyHtml.orEmpty()).count())
        }

    @Test
    fun `parseMailtoUri preserves plus signs, merges to query parameter, and avoids double-decoding`() {
        val parsed =
            parseMailtoUri(
                "mailto:alice+tag@example.com,bob%2Bnews@example.com" +
                    "?to=carol+work@example.com" +
                    "&cc=dave+cc@example.com" +
                    "&bcc=erin%2Bbcc@example.com" +
                    "&subject=A+B%20%2B%20C%20%252B" +
                    "&body=Hello%20%E4%B8%96%E7%95%8C%201+1=2%2050%",
            )

        assertEquals(
            listOf("alice+tag@example.com", "bob+news@example.com", "carol+work@example.com"),
            parsed.to,
        )
        assertEquals(listOf("dave+cc@example.com"), parsed.cc)
        assertEquals(listOf("erin+bcc@example.com"), parsed.bcc)
        assertEquals("A+B + C %2B", parsed.subject)
        assertEquals("Hello 世界 1+1=2 50%", parsed.body)

        val queryOnly = parseMailtoUri("mailto:?to=support+urgent@example.com&subject=Ping+Pong")
        assertEquals(listOf("support+urgent@example.com"), queryOnly.to)
        assertEquals("Ping+Pong", queryOnly.subject)
    }

    @Test
    fun `mailto URI merges plus-tagged recipients, to query, and ACTION_SENDTO intent extras`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            prefillTo = listOf("extra+to@example.com"),
                            prefillCc = listOf("extra+cc@example.com"),
                            prefillBcc = listOf("extra+bcc@example.com"),
                            prefillSubject = "Intent Subject +1",
                            prefillBody = "Intent Body +2",
                            mailtoUri = "mailto:alice+tag@example.com?to=bob+query@example.com&cc=carol+cc@example.com",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(
                listOf("extra+to@example.com", "alice+tag@example.com", "bob+query@example.com"),
                state.to.map { it.email },
            )
            assertEquals(
                listOf("extra+cc@example.com", "carol+cc@example.com"),
                state.cc.map { it.email },
            )
            assertEquals(listOf("extra+bcc@example.com"), state.bcc.map { it.email })
            assertEquals("Intent Subject +1", state.subject)
            assertEquals("Intent Body +2", state.body)
        }

    @Test
    fun `initial shared attachment errors surface oversized and unreadable filenames while keeping valid attachments`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val tempDir = createTempDirectory("compose-shared-att-test").toFile()
            try {
                val validFile = File(tempDir, "notes.txt").apply { writeText("hello") }
                val validAttachment =
                    OutgoingAttachment(
                        path = validFile.absolutePath,
                        filename = "notes.txt",
                        mimeType = "text/plain",
                    )

                val mixedOversizedVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                sharedAttachments = listOf(validAttachment),
                                oversizedFilenames = listOf("video.mp4"),
                            ),
                        savedStateHandle = SavedStateHandle(),
                    )
                advanceUntilIdle()

                assertEquals(listOf(validAttachment), mixedOversizedVm.uiState.value.attachments)
                assertEquals(R.string.compose_error_attachment_too_large, mixedOversizedVm.uiState.value.errorResId)
                assertEquals("video.mp4", mixedOversizedVm.uiState.value.errorArg)

                val multiOversizedVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                oversizedFilenames = listOf("a.zip", "b.zip"),
                            ),
                        savedStateHandle = SavedStateHandle(),
                    )
                advanceUntilIdle()

                assertEquals(R.string.compose_error_attachments_too_large_multiple, multiOversizedVm.uiState.value.errorResId)
                assertEquals("2", multiOversizedVm.uiState.value.errorArg)

                val unreadableVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                unreadableFilenames = listOf("locked.pdf"),
                            ),
                        savedStateHandle = SavedStateHandle(),
                    )
                advanceUntilIdle()

                assertEquals(R.string.compose_error_attachment_unreadable, unreadableVm.uiState.value.errorResId)
                assertEquals("locked.pdf", unreadableVm.uiState.value.errorArg)
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `outbox edit restores rich HTML alias named recipients and attachments unmodified without duplicating defaults`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()
            val accountId =
                repo.accounts.value
                    .first()
                    .id
            settings.setSignature(accountId, "Account Default Sig")
            settings.setSentFromFooter(true)

            val tempDir = createTempDirectory("compose-outbox-edit-test").toFile()
            try {
                val stagedFile = File(tempDir, "spec.pdf").apply { writeText("pdf-bytes") }
                val stagedAttachment =
                    OutgoingAttachment(
                        path = stagedFile.absolutePath,
                        filename = "spec.pdf",
                        mimeType = "application/pdf",
                    )
                val htmlBody =
                    ComposeRichText.toHtml(
                        bodyMarkdown = "Please review **v2** at [Specs](https://puremail.app/specs).",
                        signature = "Custom Outbox Sig",
                        includeSentFromFooter = false,
                        quotedText = "On Dec 23, 2026, Maya <maya@studio.co> wrote:\n> Ready?",
                    )
                val outboxEntry =
                    gateway.enqueueFakeOutbox(
                        draft =
                            Draft(
                                accountId = accountId,
                                from = Address("Alex Alias", "alias@example.com"),
                                to = listOf(Address("Maya Chen", "maya@studio.co")),
                                cc = listOf(Address("Sam Lee", "sam@studio.co")),
                                bcc = listOf(Address("Hidden Boss", "boss@studio.co")),
                                subject = "Launch Plan",
                                bodyText = "Please review v2 at Specs (https://puremail.app/specs).",
                                bodyHtml = htmlBody,
                                attachments = listOf(stagedAttachment),
                            ),
                    )
                val reconstructed = repo.editOutboxMessage(outboxEntry.id, tempDir.absolutePath)
                assertTrue(gateway.isOutboxEditPaused(outboxEntry.id))

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.NEW,
                                accountId = reconstructed.accountId,
                                outboxOpId = outboxEntry.id,
                                prefillTo = reconstructed.to.map(::formatAddressForPrefill),
                                prefillCc = reconstructed.cc.map(::formatAddressForPrefill),
                                prefillBcc = reconstructed.bcc.map(::formatAddressForPrefill),
                                prefillSubject = reconstructed.subject,
                                prefillBody = reconstructed.bodyText,
                                prefillBodyHtml = reconstructed.bodyHtml,
                                prefillFromEmail = reconstructed.from?.email,
                                prefillFromName = reconstructed.from?.name,
                                sharedAttachments = reconstructed.attachments,
                            ),
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                    )
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(outboxEntry.id, state.outboxOpId)
                assertFalse(state.hasUnsavedChanges)
                // Predictive-back safe even with pre-existing Outbox attachments.
                assertFalse(state.shouldConfirmDiscard)
                assertEquals(Address("Alex Alias", "alias@example.com"), state.selectedFrom)
                assertEquals(listOf(Address("Maya Chen", "maya@studio.co")), state.to)
                assertEquals(listOf(Address("Sam Lee", "sam@studio.co")), state.cc)
                assertEquals(listOf(Address("Hidden Boss", "boss@studio.co")), state.bcc)
                assertEquals("Please review **v2** at [Specs](https://puremail.app/specs).", state.body)
                assertEquals("Custom Outbox Sig", state.signature)
                assertFalse(state.includeSentFromFooter)
                assertEquals("On Dec 23, 2026, Maya <maya@studio.co> wrote:\n> Ready?", state.quotedText)
                assertEquals(listOf(stagedAttachment), state.attachments)

                // Unmodified close releases pause, preserves outbox item, saves no draft, and cleans up staged file.
                val closeResult = vm.prepareToClose()
                advanceUntilIdle()
                assertEquals(ComposeCloseResult.ReadyToClose, closeResult)
                assertFalse(gateway.isOutboxEditPaused(outboxEntry.id))
                assertTrue(repo.outboxMessages.value.any { it.id == outboxEntry.id })
                assertTrue(gateway.savedDrafts.isEmpty())
                assertFalse(stagedFile.exists())
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `outbox edit modified send scheduleSend and saveDraft atomically commit paused entry`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.setUndoSendDelaySeconds(0)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            // 1. Modified send atomically replaces paused outbox entry.
            val sendEntry =
                gateway.enqueueFakeOutbox(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Alice", "alice@example.com")),
                            subject = "Original",
                            bodyText = "Body v1\n\n-- \nMy Sig",
                        ),
                )
            val sendDraft = repo.editOutboxMessage(sendEntry.id, "/tmp")
            val sendVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = sendDraft.accountId,
                            outboxOpId = sendEntry.id,
                            prefillTo = sendDraft.to.map(::formatAddressForPrefill),
                            prefillSubject = sendDraft.subject,
                            prefillBody = sendDraft.bodyText,
                        ),
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()
            assertEquals("Body v1", sendVm.uiState.value.body)
            assertEquals("My Sig", sendVm.uiState.value.signature)

            sendVm.updateSubject("Updated Subject")
            assertTrue(sendVm.uiState.value.hasUnsavedChanges)
            assertTrue(sendVm.uiState.value.shouldConfirmDiscard)
            sendVm.send()
            advanceUntilIdle()

            assertEquals(ComposeStatus.Queued, sendVm.uiState.value.status)
            assertEquals(null, sendVm.uiState.value.outboxOpId)
            assertTrue(repo.outboxMessages.value.none { it.id == sendEntry.id })
            assertTrue(gateway.sentDrafts.any { it.subject == "Updated Subject" })

            // 2. Modified scheduleSend atomically replaces paused outbox entry.
            val schedEntry =
                gateway.enqueueFakeOutbox(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Bob", "bob@example.com")),
                            subject = "Scheduled Original",
                            bodyText = "Later",
                        ),
                )
            val schedDraft = repo.editOutboxMessage(schedEntry.id, "/tmp")
            val schedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = schedDraft.accountId,
                            outboxOpId = schedEntry.id,
                            prefillTo = schedDraft.to.map(::formatAddressForPrefill),
                            prefillSubject = schedDraft.subject,
                            prefillBody = schedDraft.bodyText,
                        ),
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()
            val futureTs = System.currentTimeMillis() + 3_600_000L
            schedVm.updateSubject("Rescheduled Subject")
            schedVm.scheduleSend(futureTs)
            advanceUntilIdle()

            assertEquals(ComposeStatus.Queued, schedVm.uiState.value.status)
            assertTrue(repo.outboxMessages.value.none { it.id == schedEntry.id })
            assertTrue(
                repo.outboxMessages.value.any {
                    it.subject == "Rescheduled Subject" && it.scheduledAt == futureTs
                },
            )

            // 3. Modified saveDraft atomically removes paused outbox entry and saves draft.
            val draftEntry =
                gateway.enqueueFakeOutbox(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Carol", "carol@example.com")),
                            subject = "Move to Drafts",
                            bodyText = "Draft body",
                        ),
                )
            val moveDraft = repo.editOutboxMessage(draftEntry.id, "/tmp")
            val draftVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = moveDraft.accountId,
                            outboxOpId = draftEntry.id,
                            prefillTo = moveDraft.to.map(::formatAddressForPrefill),
                            prefillSubject = moveDraft.subject,
                            prefillBody = moveDraft.bodyText,
                        ),
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()
            draftVm.updateBody("Edited draft body")
            draftVm.saveDraft()
            advanceUntilIdle()

            assertEquals(null, draftVm.uiState.value.outboxOpId)
            assertTrue(repo.outboxMessages.value.none { it.id == draftEntry.id })
            assertTrue(gateway.savedDrafts.any { it.bodyText.contains("Edited draft body") })
        }

    @Test
    fun `outbox edit undo send keeps pause during hold window and restores outboxOpId on undo`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.setUndoSendDelaySeconds(5)
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            val entry =
                gateway.enqueueFakeOutbox(
                    draft =
                        Draft(
                            accountId = accountId,
                            to = listOf(Address("Alice", "alice@example.com")),
                            subject = "Undo Outbox Edit",
                            bodyText = "Check undo",
                        ),
                )
            val reconstructed = repo.editOutboxMessage(entry.id, "/tmp")
            var reopenedParams: ComposeInitialParams? = null
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = reconstructed.accountId,
                            outboxOpId = entry.id,
                            prefillTo = reconstructed.to.map(::formatAddressForPrefill),
                            prefillSubject = reconstructed.subject,
                            prefillBody = reconstructed.bodyText,
                        ),
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    onUndoSend = { reopenedParams = it },
                )
            advanceUntilIdle()

            vm.updateBody("Updated before undo")
            vm.send()
            advanceUntilIdle()

            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            // Original outbox entry stays paused during the undo window.
            assertTrue(gateway.isOutboxEditPaused(entry.id))

            // Tapping Undo cancels commit and reopens Compose still owning outboxOpId.
            assertTrue(undoManager.undo())
            advanceUntilIdle()

            assertNotNull(reopenedParams)
            assertEquals(entry.id, reopenedParams?.outboxOpId)
            assertTrue(gateway.isOutboxEditPaused(entry.id))
            assertTrue(gateway.sentDrafts.isEmpty())
        }

    @Test
    fun `outbox edit unmodified back navigation via onCleared releases pause and deletes staged attachments`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            val tempDir = createTempDirectory("compose-outbox-clear-test").toFile()
            try {
                val stagedFile = File(tempDir, "notes.txt").apply { writeText("content") }
                val stagedAttachment =
                    OutgoingAttachment(
                        path = stagedFile.absolutePath,
                        filename = "notes.txt",
                        mimeType = "text/plain",
                    )
                val entry =
                    gateway.enqueueFakeOutbox(
                        draft =
                            Draft(
                                accountId = accountId,
                                to = listOf(Address("Alice", "alice@example.com")),
                                subject = "Back Nav Test",
                                bodyText = "Unmodified body",
                                attachments = listOf(stagedAttachment),
                            ),
                    )
                val reconstructed = repo.editOutboxMessage(entry.id, tempDir.absolutePath)
                assertTrue(gateway.isOutboxEditPaused(entry.id))

                val store = ViewModelStore()
                val vm =
                    ViewModelProvider(
                        store,
                        viewModelFactory {
                            initializer {
                                ComposeViewModel(
                                    mailRepository = repo,
                                    settingsRepository = settings,
                                    initialParams =
                                        ComposeInitialParams(
                                            mode = ComposeMode.NEW,
                                            accountId = reconstructed.accountId,
                                            outboxOpId = entry.id,
                                            prefillTo = reconstructed.to.map(::formatAddressForPrefill),
                                            prefillSubject = reconstructed.subject,
                                            prefillBody = reconstructed.bodyText,
                                            sharedAttachments = reconstructed.attachments,
                                        ),
                                    savedStateHandle = SavedStateHandle(),
                                    operationScope = backgroundScope,
                                )
                            }
                        },
                    )[ComposeViewModel::class.java]
                advanceUntilIdle()
                assertFalse(vm.uiState.value.shouldConfirmDiscard)

                // Simulates native predictive-back pop destroying ComposeViewModel.
                store.clear()
                advanceUntilIdle()

                assertFalse(gateway.isOutboxEditPaused(entry.id))
                assertTrue(repo.outboxMessages.value.any { it.id == entry.id })
                assertTrue(gateway.savedDrafts.isEmpty())
                assertFalse(stagedFile.exists())
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `FORWARD dispatches single saveAttachments batch, preserves order, and reports partial failure`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emailId = "batch-forward-5"
            val fiveAttachments =
                listOf(
                    Attachment(0, "alpha.pdf", "application/pdf", 10_000.0),
                    Attachment(1, "beta.csv", "text/csv", 20_000.0),
                    Attachment(2, "gamma.png", "image/png", 30_000.0),
                    Attachment(3, "delta.txt", "text/plain", 40_000.0),
                    Attachment(4, "epsilon.zip", "application/zip", 50_000.0),
                )
            baseGateway.seedEmail(
                email =
                    EmailSummary(
                        id = emailId,
                        accountId = "acc-1",
                        threadId = "9910",
                        subject = "Five Attachments",
                        from = listOf(Address("Sender", "sender@example.com")),
                        to = listOf(Address("Alex", "alex@example.com")),
                        preview = "Five files.",
                        receivedAt = 1_765_850_000_000.0,
                        hasAttachment = true,
                    ),
                mailboxId = "11",
                body = RenderedBody(html = null, text = "Five files.", attachments = fiveAttachments),
            )
            var singleCalls = 0
            val batchCalls = mutableListOf<List<Int>>()
            val trackingGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachment(
                        emailId: String,
                        index: Int,
                        directory: String,
                    ): String {
                        singleCalls++
                        return baseGateway.saveAttachment(emailId, index, directory)
                    }

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        batchCalls += indices
                        return indices.map { index ->
                            if (index == 2) {
                                SavedAttachmentResult(index = index, error = "attachment exceeds maximum size")
                            } else {
                                SavedAttachmentResult(
                                    index = index,
                                    path = baseGateway.saveAttachment(emailId, index, directory),
                                )
                            }
                        }
                    }
                }
            val cacheRoot = createTempDirectory("puremail-forward-batch").toFile()
            try {
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(trackingGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.FORWARD,
                                replyToEmailId = emailId,
                                threadId = "9910",
                                mailboxId = "11",
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = cacheRoot,
                    )
                advanceUntilIdle()

                assertEquals(0, singleCalls)
                assertEquals(listOf(listOf(0, 1, 2, 3, 4)), batchCalls)
                assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
                assertEquals(
                    listOf("alpha.pdf", "beta.csv", "delta.txt", "epsilon.zip"),
                    vm.uiState.value.attachments
                        .map { it.filename },
                )
                assertEquals(R.string.compose_error_forward_attachment_failed_one, vm.uiState.value.errorResId)
            } finally {
                cacheRoot.deleteRecursively()
            }
        }

    @Test
    fun `EDIT_DRAFT, retry, and process-death recovery each dispatch one saveAttachments batch`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val draftsMailbox = delegate.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val stagingRoot = createTempDirectory("puremail-draft-batch-flows").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val files =
                    listOf("a.pdf", "b.pdf", "c.pdf").map { name ->
                        File(pickedDir, name).apply { writeBytes(ByteArray(64)) }
                    }
                delegate.saveDraft(
                    Draft(
                        accountId = "acc-1",
                        to = listOf(Address(null, "bob@example.com")),
                        subject = "Batch Draft",
                        bodyText = "Body",
                        attachments =
                            files.map { file ->
                                OutgoingAttachment(file.absolutePath, file.name, "application/pdf")
                            },
                    ),
                )
                val draftThread =
                    delegate
                        .listThreads(
                            scope =
                                top.xihale.puremail.core.ThreadScope
                                    .Mailbox(draftsMailbox.id),
                        ).threads
                        .first()
                val draftId = draftThread.latest.id

                var singleCalls = 0
                val batchCalls = mutableListOf<List<Int>>()
                var failIndexOne = true
                val trackingGateway =
                    object : MailCoreGateway by delegate {
                        override suspend fun saveAttachment(
                            emailId: String,
                            index: Int,
                            directory: String,
                        ): String {
                            singleCalls++
                            return delegate.saveAttachment(emailId, index, directory)
                        }

                        override suspend fun saveAttachments(
                            emailId: String,
                            indices: List<Int>,
                            directory: String,
                        ): List<SavedAttachmentResult> {
                            batchCalls += indices
                            return indices.map { index ->
                                if (emailId == draftId && index == 1 && failIndexOne) {
                                    SavedAttachmentResult(index = index, error = "not found")
                                } else {
                                    val path = delegate.saveAttachment(emailId, index, directory)
                                    File(path).apply {
                                        parentFile?.mkdirs()
                                        writeBytes(ByteArray(64))
                                    }
                                    SavedAttachmentResult(index = index, path = path)
                                }
                            }
                        }
                    }

                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(trackingGateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val savedState = SavedStateHandle()
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = draftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = savedState,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()

                // 1. EDIT_DRAFT issued a single batch for all 3 attachments and isolated failure on index 1.
                assertEquals(0, singleCalls)
                assertEquals(listOf(listOf(0, 1, 2)), batchCalls)
                assertEquals(
                    listOf("a.pdf", "c.pdf"),
                    vm.uiState.value.attachments
                        .map { it.filename },
                )
                assertEquals(R.string.compose_error_draft_attachment_failed_one, vm.uiState.value.errorResId)

                // 2. Manual retry dispatches one batch for the missing attachment and restores order.
                failIndexOne = false
                vm.retryDraftAttachmentExtraction()
                advanceUntilIdle()
                assertEquals(2, batchCalls.size)
                assertEquals(
                    listOf("a.pdf", "c.pdf", "b.pdf").sorted(),
                    vm.uiState.value.attachments
                        .map { it.filename }
                        .sorted(),
                )
                assertNull(vm.uiState.value.errorResId)

                // 3. Process-death recovery deletes cached files and recovers via a single batch call.
                vm.uiState.value.attachments
                    .forEach { File(it.path).delete() }
                val recoveredVm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.EDIT_DRAFT,
                                accountId = "acc-1",
                                draftEmailId = draftId,
                                threadId = draftThread.threadId,
                                mailboxId = draftsMailbox.id,
                            ),
                        savedStateHandle = savedState,
                        attachmentCacheDir = stagingRoot,
                        autosaveDebounceMs = 500L,
                    )
                advanceUntilIdle()
                assertEquals(0, singleCalls)
                assertEquals(3, batchCalls.size)
                assertEquals(3, recoveredVm.uiState.value.attachments.size)
                assertNull(recoveredVm.uiState.value.errorResId)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `file checks, attachment edits, discard, and onCleared cleanup dispatch onto injected ioDispatcher`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val ioDispatches = AtomicInteger(0)
            val trackingIoDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        ioDispatches.incrementAndGet()
                        testDispatcher.dispatch(context, block)
                    }
                }

            val stagingRoot = createTempDirectory("puremail-io-dispatcher").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val sharedFile = File(pickedDir, "shared.pdf").apply { writeBytes(ByteArray(512)) }
                val pickedFile = File(pickedDir, "picked.pdf").apply { writeBytes(ByteArray(1024)) }
                val unknownSizeFile = File(pickedDir, "unknown.pdf").apply { writeBytes(ByteArray(256)) }
                val oversizedFile = File(pickedDir, "oversized.bin").apply { writeBytes(ByteArray(64)) }
                val outboxFile = File(stagingRoot, "outbox-edit.txt").apply { writeBytes(ByteArray(128)) }

                val sharedAtt = OutgoingAttachment(sharedFile.absolutePath, "shared.pdf", "application/pdf")
                val pickedAtt = OutgoingAttachment(pickedFile.absolutePath, "picked.pdf", "application/pdf")
                val unknownSizeAtt = OutgoingAttachment(unknownSizeFile.absolutePath, "unknown.pdf", "application/pdf")
                val oversizedAtt = OutgoingAttachment(oversizedFile.absolutePath, "oversized.bin", "application/octet-stream")

                val handle = SavedStateHandle()
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW, sharedAttachments = listOf(sharedAtt)),
                        savedStateHandle = handle,
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = trackingIoDispatcher,
                    )
                // Constructor must not stat sharedAttachments synchronously on the main thread.
                assertTrue(
                    vm.uiState.value.attachmentSizes
                        .isEmpty(),
                )
                assertEquals(0, ioDispatches.get())

                advanceUntilIdle()
                assertEquals(512L, vm.uiState.value.attachmentSizes[sharedAtt.path])
                val dispatchesAfterInit = ioDispatches.get()
                assertTrue("Expected initialize() to dispatch file checks onto ioDispatcher", dispatchesAfterInit > 0)

                // Document picker path with knownSizes updates UI state and SavedStateHandle immediately,
                // while deleting rejected oversized files and syncing staging paths on ioDispatcher.
                vm.addAttachments(
                    newAttachments = listOf(pickedAtt, oversizedAtt),
                    knownSizes =
                        mapOf(
                            pickedAtt.path to 1024L,
                            oversizedAtt.path to MAX_COMPOSE_ATTACHMENT_BYTES + 1L,
                        ),
                )
                assertTrue(pickedAtt in vm.uiState.value.attachments)
                assertTrue(handle.contains(ComposeViewModel.KEY_ATTACHMENTS))
                assertTrue("Oversized file deletion should not run synchronously on main thread", oversizedFile.exists())

                runCurrent()
                assertFalse(oversizedFile.exists())
                val dispatchesAfterKnownAdd = ioDispatches.get()
                assertTrue(dispatchesAfterKnownAdd > dispatchesAfterInit)

                // Missing knownSizes dispatches size resolution onto ioDispatcher.
                vm.addAttachments(listOf(unknownSizeAtt))
                assertFalse(unknownSizeAtt in vm.uiState.value.attachments)
                runCurrent()
                assertEquals(256L, vm.uiState.value.attachmentSizes[unknownSizeAtt.path])
                val dispatchesAfterUnknownAdd = ioDispatches.get()
                assertTrue(dispatchesAfterUnknownAdd > dispatchesAfterKnownAdd)

                // No-draft discardDraft dispatches staged cleanup onto ioDispatcher.
                vm.discardDraft()
                assertTrue("No-draft discard cleanup should not run synchronously on main thread", sharedFile.exists())
                runCurrent()
                assertFalse(sharedFile.exists())
                assertFalse(pickedFile.exists())
                assertFalse(unknownSizeFile.exists())
                val dispatchesAfterDiscard = ioDispatches.get()
                assertTrue(dispatchesAfterDiscard > dispatchesAfterUnknownAdd)

                // onCleared dispatches outbox staged file deletion onto ioDispatcher via operationScope.
                val outboxAtt = OutgoingAttachment(outboxFile.absolutePath, "outbox-edit.txt", "text/plain")
                val store = ViewModelStore()
                ViewModelProvider(
                    store,
                    viewModelFactory {
                        initializer {
                            ComposeViewModel(
                                mailRepository = repo,
                                settingsRepository = settings,
                                initialParams =
                                    ComposeInitialParams(
                                        mode = ComposeMode.NEW,
                                        outboxOpId = "outbox-op-io-test",
                                        sharedAttachments = listOf(outboxAtt),
                                    ),
                                savedStateHandle = SavedStateHandle(),
                                operationScope = backgroundScope,
                                attachmentCacheDir = stagingRoot,
                                ioDispatcher = trackingIoDispatcher,
                            )
                        }
                    },
                )[ComposeViewModel::class.java]
                advanceUntilIdle()
                val dispatchesBeforeClear = ioDispatches.get()

                store.clear()
                assertTrue("onCleared cleanup should not delete files synchronously on main thread", outboxFile.exists())
                runCurrent()
                assertFalse(outboxFile.exists())
                assertTrue(ioDispatches.get() > dispatchesBeforeClear)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `removeRecipient stores undo snapshot and undoPendingRemoval restores exact field and index`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            prefillTo = listOf("Alice <alice@example.com>", "Bob <bob@example.com>", "Carol <carol@example.com>"),
                            prefillCc = listOf("Dan <dan@example.com>", "Eve <eve@example.com>"),
                            prefillBcc = listOf("Frank <frank@example.com>"),
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            // Remove middle recipient from To
            vm.removeRecipient(RecipientField.TO, "bob@example.com")
            assertEquals(
                listOf("alice@example.com", "carol@example.com"),
                vm.uiState.value.to
                    .map { it.email },
            )
            val toUndo = vm.uiState.value.pendingUndo as? ComposeUndoAction.RemovedRecipient
            assertNotNull(toUndo)
            assertEquals(RecipientField.TO, toUndo!!.field)
            assertEquals(1, toUndo.index)
            assertEquals("Bob", toUndo.address.name)

            // Undo restores Bob at index 1
            vm.undoPendingRemoval()
            assertNull(vm.uiState.value.pendingUndo)
            assertEquals(
                listOf("alice@example.com", "bob@example.com", "carol@example.com"),
                vm.uiState.value.to
                    .map { it.email },
            )
            assertEquals(
                "Bob",
                vm.uiState.value.to[1]
                    .name,
            )

            // Remove from Cc and restore at index 0
            vm.removeRecipient(RecipientField.CC, "dan@example.com")
            assertEquals(
                listOf("eve@example.com"),
                vm.uiState.value.cc
                    .map { it.email },
            )
            vm.undoPendingRemoval()
            assertEquals(
                listOf("dan@example.com", "eve@example.com"),
                vm.uiState.value.cc
                    .map { it.email },
            )

            // Remove from Bcc and restore
            vm.removeRecipient(RecipientField.BCC, "frank@example.com")
            assertTrue(
                vm.uiState.value.bcc
                    .isEmpty(),
            )
            vm.undoPendingRemoval()
            assertEquals(
                listOf("frank@example.com"),
                vm.uiState.value.bcc
                    .map { it.email },
            )
        }

    @Test
    fun `moveRecipient moves address across To, Cc, and Bcc and expands CcBcc`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            prefillTo = listOf("Elena Rostova <elena@studio-north.design>"),
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()
            assertFalse(vm.uiState.value.showCcBcc)

            vm.moveRecipient(RecipientField.TO, RecipientField.CC, "elena@studio-north.design")
            assertTrue(
                vm.uiState.value.to
                    .isEmpty(),
            )
            assertEquals(
                listOf("elena@studio-north.design"),
                vm.uiState.value.cc
                    .map { it.email },
            )
            assertEquals(
                "Elena Rostova",
                vm.uiState.value.cc
                    .first()
                    .name,
            )
            assertTrue(vm.uiState.value.showCcBcc)

            vm.moveRecipient(RecipientField.CC, RecipientField.BCC, "elena@studio-north.design")
            assertTrue(
                vm.uiState.value.cc
                    .isEmpty(),
            )
            assertEquals(
                listOf("elena@studio-north.design"),
                vm.uiState.value.bcc
                    .map { it.email },
            )

            vm.moveRecipient(RecipientField.BCC, RecipientField.TO, "elena@studio-north.design")
            assertTrue(
                vm.uiState.value.bcc
                    .isEmpty(),
            )
            assertEquals(
                listOf("elena@studio-north.design"),
                vm.uiState.value.to
                    .map { it.email },
            )
        }

    @Test
    fun `removeAttachment protects staged path until undo completes or is dismissed`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot = createTempDirectory("compose-undo-staging").toFile()
            try {
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
                val file1 = File(pickedDir, "first.pdf").apply { writeBytes(ByteArray(1024)) }
                val file2 = File(pickedDir, "second.xlsx").apply { writeBytes(ByteArray(2048)) }
                val att1 = OutgoingAttachment(path = file1.absolutePath, filename = "first.pdf", mimeType = "application/pdf")
                val att2 = OutgoingAttachment(path = file2.absolutePath, filename = "second.xlsx", mimeType = "application/vnd.ms-excel")

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                vm.addAttachments(
                    newAttachments = listOf(att1, att2),
                    knownSizes = mapOf(att1.path to 1024L, att2.path to 2048L),
                )
                advanceUntilIdle()

                // Remove first attachment
                vm.removeAttachment(att1.path)
                advanceUntilIdle()

                assertEquals(listOf(att2), vm.uiState.value.attachments)
                assertFalse(att1.path in vm.uiState.value.attachmentSizes)
                val attUndo = vm.uiState.value.pendingUndo as? ComposeUndoAction.RemovedAttachment
                assertNotNull(attUndo)
                assertEquals(0, attUndo!!.index)
                assertEquals(1024L, attUndo.sizeBytes)
                // Removed file path stays protected in ComposeAttachmentStaging while undo is active
                assertTrue(file1.canonicalPath in ComposeAttachmentStaging.activePaths())

                // Undo restores att1 at index 0 with exact byte size
                vm.undoPendingRemoval()
                advanceUntilIdle()

                assertNull(vm.uiState.value.pendingUndo)
                assertEquals(listOf(att1, att2), vm.uiState.value.attachments)
                assertEquals(1024L, vm.uiState.value.attachmentSizes[att1.path])
                assertTrue(file1.canonicalPath in ComposeAttachmentStaging.activePaths())

                // Remove again and dismiss undo -> path is no longer protected and no error is leaked
                vm.removeAttachment(att1.path)
                advanceUntilIdle()
                val secondUndoId =
                    vm.uiState.value.pendingUndo!!
                        .id
                assertTrue(file1.canonicalPath in ComposeAttachmentStaging.activePaths())

                vm.dismissPendingUndo(secondUndoId)
                advanceUntilIdle()

                assertNull(vm.uiState.value.pendingUndo)
                assertNull(vm.uiState.value.error)
                assertFalse(file1.canonicalPath in ComposeAttachmentStaging.activePaths())
                assertTrue(file2.canonicalPath in ComposeAttachmentStaging.activePaths())

                // Stale undoId dismissal does not clear a newer removal's undo snapshot
                vm.removeAttachment(att2.path)
                advanceUntilIdle()
                val thirdUndoId =
                    vm.uiState.value.pendingUndo!!
                        .id
                vm.dismissPendingUndo(secondUndoId)
                assertEquals(
                    thirdUndoId,
                    vm.uiState.value.pendingUndo
                        ?.id,
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    private fun kotlinx.coroutines.test.TestScope.awaitLatchPumpingMain(
        latch: java.util.concurrent.CountDownLatch,
        timeoutMs: Long = 5_000L,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            if (latch.await(10, java.util.concurrent.TimeUnit.MILLISECONDS)) return true
        }
        runCurrent()
        return latch.count == 0L
    }

    @Test
    fun `stagePickedSources emits live staging state, gates send and close, and promotes completed file`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-live").toFile()
            val releaseGate = java.util.concurrent.CountDownLatch(1)
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val startedReading = java.util.concurrent.CountDownLatch(1)
                val chunkBytes = ByteArray(150 * 1024) { 0x2A }
                val source =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata =
                            PickedAttachmentMetadata(
                                filename = "Architecture_Deck.pdf",
                                mimeType = "application/pdf",
                                declaredSizeBytes = chunkBytes.size.toLong() * 2L,
                            )

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var chunksSent = 0

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (chunksSent == 0) {
                                        chunksSent++
                                        val count = minOf(len, chunkBytes.size)
                                        System.arraycopy(chunkBytes, 0, b, off, count)
                                        startedReading.countDown()
                                        return count
                                    }
                                    if (chunksSent == 1) {
                                        releaseGate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                        chunksSent++
                                        val count = minOf(len, chunkBytes.size)
                                        System.arraycopy(chunkBytes, 0, b, off, count)
                                        return count
                                    }
                                    return -1
                                }
                            }
                    }

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = Dispatchers.IO,
                    )
                advanceUntilIdle()
                vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
                vm.updateSubject("Deck")

                vm.stagePickedSources(listOf(source))
                // Immediately marks staging before IO finishes
                assertTrue(vm.uiState.value.isStagingAttachments)
                assertEquals(1, vm.uiState.value.stagingAttachments.size)

                // Send, prepareScheduleSend, scheduleSend, and prepareToClose are all blocked while staging
                assertFalse(vm.prepareScheduleSend())
                vm.send()
                vm.scheduleSend(System.currentTimeMillis() + 3_600_000L)
                assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
                assertEquals(0, gateway.sentDrafts.size)

                val closeResult = vm.prepareToClose()
                assertTrue(closeResult is ComposeCloseResult.Blocked)
                assertEquals(
                    ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS,
                    (closeResult as ComposeCloseResult.Blocked).reason,
                )

                assertTrue(awaitLatchPumpingMain(startedReading))
                val inFlight =
                    vm.uiState.value.stagingAttachments
                        .single()
                assertEquals("Architecture_Deck.pdf", inFlight.filename)
                assertEquals(chunkBytes.size.toLong() * 2L, inFlight.totalBytes)
                assertTrue("Expected in-flight path registered in ComposeAttachmentStaging", ComposeAttachmentStaging.activePaths().isNotEmpty())

                releaseGate.countDown()
                val completeDeadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < completeDeadline && vm.uiState.value.isStagingAttachments) {
                    runCurrent()
                    Thread.sleep(10)
                }
                advanceUntilIdle()

                assertFalse(vm.uiState.value.isStagingAttachments)
                assertEquals(1, vm.uiState.value.attachments.size)
                val promoted =
                    vm.uiState.value.attachments
                        .single()
                assertEquals("Architecture_Deck.pdf", promoted.filename)
                assertTrue(File(promoted.path).isFile)
                assertTrue(vm.prepareScheduleSend())
            } finally {
                releaseGate.countDown()
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `cancelStagingAttachment cancels only target copy and deletes its partial file`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-cancel").toFile()
            val slowGate = java.util.concurrent.CountDownLatch(1)
            val fastGate = java.util.concurrent.CountDownLatch(1)
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val slowStarted = java.util.concurrent.CountDownLatch(1)

                val slowSource =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("slow.bin", "application/octet-stream", 1_000_000L)

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var sentFirst = false

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (!sentFirst) {
                                        sentFirst = true
                                        val count = minOf(len, 16 * 1024)
                                        slowStarted.countDown()
                                        return count
                                    }
                                    slowGate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    return -1
                                }
                            }
                    }

                val fastSource =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("fast.txt", "text/plain", 32L)

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var done = false

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (done) return -1
                                    fastGate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    done = true
                                    val data = "hello puremail".toByteArray()
                                    System.arraycopy(data, 0, b, off, data.size)
                                    return data.size
                                }
                            }
                    }

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = Dispatchers.IO,
                    )
                advanceUntilIdle()

                vm.stagePickedSources(listOf(slowSource, fastSource))
                assertTrue(awaitLatchPumpingMain(slowStarted))

                val slowId =
                    vm.uiState.value.stagingAttachments
                        .first { it.filename == "slow.bin" }
                        .id
                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val slowFileBeforeCancel = pickedDir.listFiles()?.firstOrNull { it.name.endsWith("_slow.bin") }
                assertNotNull(slowFileBeforeCancel)

                vm.cancelStagingAttachment(slowId)
                slowGate.countDown()
                fastGate.countDown()

                val doneDeadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < doneDeadline &&
                    (vm.uiState.value.isStagingAttachments || slowFileBeforeCancel!!.exists())
                ) {
                    runCurrent()
                    Thread.sleep(10)
                }
                advanceUntilIdle()

                assertFalse("Cancelled partial file must be deleted", slowFileBeforeCancel!!.exists())
                assertEquals(
                    listOf("fast.txt"),
                    vm.uiState.value.attachments
                        .map { it.filename },
                )
                assertFalse(vm.uiState.value.isStagingAttachments)
            } finally {
                slowGate.countDown()
                fastGate.countDown()
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `stagePickedSources rejects pre-stream oversized, mid-stream oversized, and unreadable files`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-limits").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                var openedDeclaredOversized = false
                val declaredOversized =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("huge.zip", "application/zip", MAX_COMPOSE_ATTACHMENT_BYTES + 1L)

                        override fun openInputStream(): java.io.InputStream? {
                            openedDeclaredOversized = true
                            return null
                        }
                    }

                vm.stagePickedSources(listOf(declaredOversized))
                advanceUntilIdle()
                assertFalse("Pre-stream oversized file must not be opened", openedDeclaredOversized)
                assertFalse(vm.uiState.value.isStagingAttachments)
                assertTrue(
                    vm.uiState.value.attachments
                        .isEmpty(),
                )
                assertEquals(R.string.compose_error_attachment_too_large, vm.uiState.value.errorResId)
                assertEquals("huge.zip", vm.uiState.value.errorArg)

                val midStreamOversized =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("lying.bin", "application/octet-stream", null)

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var remaining = MAX_COMPOSE_ATTACHMENT_BYTES + 32_768L

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (remaining <= 0L) return -1
                                    val n = minOf(len.toLong(), remaining).toInt()
                                    remaining -= n
                                    return n
                                }
                            }
                    }

                vm.stagePickedSources(listOf(midStreamOversized))
                advanceUntilIdle()
                assertFalse(vm.uiState.value.isStagingAttachments)
                assertTrue(
                    vm.uiState.value.attachments
                        .isEmpty(),
                )
                assertEquals(R.string.compose_error_attachment_too_large, vm.uiState.value.errorResId)
                assertEquals("lying.bin", vm.uiState.value.errorArg)
                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                assertTrue("Oversized partial file must be cleaned up", pickedDir.listFiles().orEmpty().isEmpty())

                val unreadable =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("broken.pdf", "application/pdf", 1024L)

                        override fun openInputStream(): java.io.InputStream? = null
                    }

                vm.stagePickedSources(listOf(unreadable))
                advanceUntilIdle()
                assertFalse(vm.uiState.value.isStagingAttachments)
                assertEquals(R.string.compose_error_attachment_unreadable, vm.uiState.value.errorResId)
                assertEquals("broken.pdf", vm.uiState.value.errorArg)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `prepareToClose with cancelStagingAttachments cancels copies and allows closing`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-close").toFile()
            val gate = java.util.concurrent.CountDownLatch(1)
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val started = java.util.concurrent.CountDownLatch(1)
                val blockedSource =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata = PickedAttachmentMetadata("cloud.pdf", "application/pdf", 500_000L)

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    started.countDown()
                                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    return -1
                                }
                            }
                    }

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = Dispatchers.IO,
                    )
                advanceUntilIdle()

                vm.stagePickedSources(listOf(blockedSource))
                assertTrue(awaitLatchPumpingMain(started))

                val blocked = vm.prepareToClose()
                assertEquals(
                    ComposeCloseResult.Blocked(ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS),
                    blocked,
                )

                val ready = vm.prepareToClose(cancelStagingAttachments = true)
                gate.countDown()
                Thread.sleep(50)
                advanceUntilIdle()
                assertEquals(ComposeCloseResult.ReadyToClose, ready)
                assertFalse(vm.uiState.value.isStagingAttachments)
            } finally {
                gate.countDown()
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `setFollowUpReminder and clearFollowUpReminder update state and pass followUpAt on send`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.setUndoSendDelaySeconds(0)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val followUpAt = System.currentTimeMillis() + 86_400_000L
            vm.setFollowUpReminder(followUpAt)
            assertEquals(followUpAt, vm.uiState.value.followUpAtMillis)

            vm.clearFollowUpReminder()
            assertNull(vm.uiState.value.followUpAtMillis)

            vm.setFollowUpReminder(followUpAt)
            vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
            vm.updateSubject("Proposal follow-up")
            vm.updateBody("Please let me know what you think.")
            vm.send()
            advanceUntilIdle()

            assertEquals(1, gateway.sentDrafts.size)
            assertEquals(followUpAt, gateway.sentDrafts.single().followUpAt)
        }

    @Test
    fun `scheduleSend rejects followUpAt at or before scheduledAt and allows followUpAt after scheduledAt`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
            vm.updateSubject("Scheduled proposal")
            vm.updateBody("See attached.")

            val scheduledAt = System.currentTimeMillis() + 7_200_000L
            vm.setFollowUpReminder(scheduledAt)
            vm.scheduleSend(scheduledAt)
            advanceUntilIdle()

            assertEquals(R.string.compose_follow_up_after_schedule_error, vm.uiState.value.errorResId)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

            val laterFollowUp = scheduledAt + 86_400_000L
            vm.setFollowUpReminder(laterFollowUp)
            vm.scheduleSend(scheduledAt)
            advanceUntilIdle()

            assertNull(vm.uiState.value.errorResId)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
        }

    @Test
    fun `setFollowUpReminder and clearFollowUpReminder mark unsaved changes and trigger autosave`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    autosaveDebounceMs = 50L,
                )
            advanceUntilIdle()

            vm.updateSubject("Draft with follow-up")
            advanceTimeBy(100L)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertEquals(1, gateway.savedDrafts.size)

            // Updating only the follow-up reminder must mark hasUnsavedChanges and autosave.
            val followUpAt = System.currentTimeMillis() + 86_400_000L
            vm.setFollowUpReminder(followUpAt)
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            advanceTimeBy(100L)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertEquals(2, gateway.savedDrafts.size)
            assertEquals(followUpAt, gateway.savedDrafts.last().followUpAt)

            // Clearing the follow-up reminder must also mark hasUnsavedChanges and autosave.
            vm.clearFollowUpReminder()
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            advanceTimeBy(100L)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertEquals(3, gateway.savedDrafts.size)
            assertNull(gateway.savedDrafts.last().followUpAt)
        }

    @Test
    fun `offline local fallback draft preserves followUpAtMillis across save and restore`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val offlineGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveDraft(draft: Draft): Unit = throw MailCoreException.InvalidInput("offline")
                }
            val fallbackStore = InMemoryLocalDraftFallbackStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = offlineGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    localDraftFallbackStore = fallbackStore,
                )
            repo.boot()
            advanceUntilIdle()

            val vm1 =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                    autosaveDebounceMs = 50L,
                )
            advanceUntilIdle()

            val followUpAt = System.currentTimeMillis() + 172_800_000L
            vm1.updateSubject("Offline follow-up draft")
            vm1.setFollowUpReminder(followUpAt)
            advanceTimeBy(100L)
            advanceUntilIdle()

            val savedFallback = fallbackStore.drafts.value.single()
            assertEquals(followUpAt, savedFallback.followUpAtMillis)

            val vm2 =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.EDIT_DRAFT, localDraftId = savedFallback.id),
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            assertEquals(followUpAt, vm2.uiState.value.followUpAtMillis)
        }

    @Test
    fun `send rejects elapsed followUpAtMillis with localized inline error`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            settings.setUndoSendDelaySeconds(0)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    operationScope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@design.studio,")
            vm.updateSubject("Stale follow-up")
            vm.updateBody("Sending after reminder elapsed.")
            vm.setFollowUpReminder(System.currentTimeMillis() - 60_000L)

            vm.send()
            advanceUntilIdle()

            assertTrue(gateway.sentDrafts.isEmpty())
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals(R.string.compose_follow_up_past_time_error, vm.uiState.value.errorResId)
        }

    @Test
    fun `stagePickedSources throttles progress to 100ms monotonic window without emitting uiState churn`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-throttle").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val clockMs = AtomicLong(1_000L)
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                        monotonicClockMs = { clockMs.get() },
                    )
                advanceUntilIdle()

                val uiStates = mutableListOf<ComposeUiState>()
                val progressSnapshots = mutableListOf<Map<String, Long>>()
                val uiCollector =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        vm.uiState.collect { uiStates += it }
                    }
                val progressCollector =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        vm.stagingProgressBytes.collect { progressSnapshots += it }
                    }
                uiStates.clear()
                progressSnapshots.clear()

                val chunkSize = 16 * 1024
                val totalChunks = 20 // 320 KB (> 128 KB old byte step)
                val source =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata =
                            PickedAttachmentMetadata(
                                filename = "throttled.bin",
                                mimeType = "application/octet-stream",
                                declaredSizeBytes = chunkSize.toLong() * totalChunks,
                            )

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var chunksDelivered = 0

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (chunksDelivered >= totalChunks) return -1
                                    chunksDelivered++
                                    when (chunksDelivered) {
                                        in 1..10 -> {
                                            // Advance less than 100 ms total across 160 KB
                                            clockMs.set(1_000L + chunksDelivered * 5L)
                                        }

                                        11 -> {
                                            // Cross the first 100 ms boundary
                                            assertTrue(
                                                "Expected zero progress emissions before 100 ms",
                                                vm.stagingProgressBytes.value.isEmpty(),
                                            )
                                            clockMs.set(1_100L)
                                        }

                                        in 12..15 -> {
                                            clockMs.set(1_150L)
                                        }

                                        16 -> {
                                            // Cross the second 100 ms boundary
                                            clockMs.set(1_200L)
                                        }

                                        else -> {
                                            clockMs.set(1_210L)
                                        }
                                    }
                                    val count = minOf(len, chunkSize)
                                    b.fill(0x5A, off, off + count)
                                    return count
                                }
                            }
                    }

                vm.stagePickedSources(listOf(source))
                advanceUntilIdle()
                uiCollector.cancel()
                progressCollector.cancel()

                // Only the two >= 100 ms boundaries emitted byte progress
                val emittedByteValues = progressSnapshots.mapNotNull { it.values.singleOrNull() }
                assertEquals(
                    listOf(11L * chunkSize, 16L * chunkSize),
                    emittedByteValues,
                )
                assertTrue(
                    "Progress map must be cleared after completion",
                    vm.stagingProgressBytes.value.isEmpty(),
                )

                // uiState must NOT emit during progress ticks: only once with metadata populated
                val statesWithFilename =
                    uiStates.filter { state ->
                        state.stagingAttachments.any { it.filename == "throttled.bin" }
                    }
                assertEquals(1, statesWithFilename.size)
                assertEquals(
                    0L,
                    statesWithFilename
                        .single()
                        .stagingAttachments
                        .single()
                        .bytesCopied,
                )

                assertFalse(vm.uiState.value.isStagingAttachments)
                val promoted =
                    vm.uiState.value.attachments
                        .single()
                assertEquals("throttled.bin", promoted.filename)
                assertEquals(chunkSize.toLong() * totalChunks, vm.uiState.value.attachmentSizes[promoted.path])
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `stagePickedSources batches initial placeholders, caps concurrency at 2, and skips disk writes when queued task is cancelled`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-staging-concurrency").toFile()
            val firstWaveGate = CountDownLatch(1)
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = Dispatchers.IO,
                    )
                advanceUntilIdle()

                val uiStates = mutableListOf<ComposeUiState>()
                val uiCollector =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        vm.uiState.collect { uiStates += it }
                    }
                uiStates.clear()

                val firstWaveStarted = CountDownLatch(ComposeViewModel.MAX_CONCURRENT_STAGING_TASKS)
                val activeCopies = AtomicInteger(0)
                val maxObservedConcurrent = AtomicInteger(0)
                val queriedFiles = ConcurrentHashMap.newKeySet<String>()
                val openedFiles = ConcurrentHashMap.newKeySet<String>()

                fun createGatedSource(
                    name: String,
                    blockOnFirstWave: Boolean,
                ): PickedAttachmentSource =
                    object : PickedAttachmentSource {
                        override fun queryMetadata(): PickedAttachmentMetadata {
                            queriedFiles += name
                            return PickedAttachmentMetadata(name, "application/octet-stream", 64L)
                        }

                        override fun openInputStream(): java.io.InputStream =
                            object : java.io.InputStream() {
                                private var done = false

                                override fun read(): Int = -1

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (done) return -1
                                    openedFiles += name
                                    val concurrent = activeCopies.incrementAndGet()
                                    maxObservedConcurrent.accumulateAndGet(concurrent, ::maxOf)
                                    try {
                                        if (blockOnFirstWave) {
                                            firstWaveStarted.countDown()
                                            firstWaveGate.await(5, TimeUnit.SECONDS)
                                        }
                                        done = true
                                        val payload = "payload-$name".toByteArray()
                                        System.arraycopy(payload, 0, b, off, payload.size)
                                        return payload.size
                                    } finally {
                                        activeCopies.decrementAndGet()
                                    }
                                }
                            }
                    }

                val sources =
                    listOf(
                        createGatedSource("file0.bin", blockOnFirstWave = true),
                        createGatedSource("file1.bin", blockOnFirstWave = true),
                        createGatedSource("file2.bin", blockOnFirstWave = false),
                        createGatedSource("file3.bin", blockOnFirstWave = false),
                    )

                vm.stagePickedSources(sources)

                // All 4 placeholders must be inserted in a single batched _uiState.update
                assertTrue(uiStates.isNotEmpty())
                assertEquals(4, uiStates.first().stagingAttachments.size)
                assertEquals(4, vm.uiState.value.stagingAttachments.size)

                // Wait for the first 2 tasks to occupy both permits
                assertTrue(awaitLatchPumpingMain(firstWaveStarted))
                Thread.sleep(50)
                runCurrent()

                assertEquals(ComposeViewModel.MAX_CONCURRENT_STAGING_TASKS, maxObservedConcurrent.get())
                assertEquals(ComposeViewModel.MAX_CONCURRENT_STAGING_TASKS, openedFiles.size)

                // Cancel one of the queued tasks while it is still waiting on stagingSemaphore
                val queuedItem =
                    vm.uiState.value.stagingAttachments
                        .first { it.filename.isEmpty() }
                vm.cancelStagingAttachment(queuedItem.id)
                assertEquals(3, vm.uiState.value.stagingAttachments.size)

                // Release permits and wait for the remaining 3 tasks to complete
                firstWaveGate.countDown()
                val doneDeadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < doneDeadline && vm.uiState.value.isStagingAttachments) {
                    runCurrent()
                    Thread.sleep(10)
                }
                advanceUntilIdle()
                uiCollector.cancel()

                assertTrue(
                    "Concurrency exceeded cap: ${maxObservedConcurrent.get()}",
                    maxObservedConcurrent.get() <= ComposeViewModel.MAX_CONCURRENT_STAGING_TASKS,
                )
                assertFalse(vm.uiState.value.isStagingAttachments)
                assertTrue(vm.stagingProgressBytes.value.isEmpty())
                assertEquals(3, vm.uiState.value.attachments.size)
                assertEquals(3, openedFiles.size)
                assertEquals(3, queriedFiles.size)
                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                assertEquals(3, pickedDir.listFiles().orEmpty().size)
            } finally {
                firstWaveGate.countDown()
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `reply formats quoted attribution and unknown sender using localized ComposeQuoteStrings`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val receivedAt = 1_735_000_000_000.0
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = "960",
                        accountId = "acc-1",
                        threadId = "9960",
                        subject = "Localized Reply",
                        from = listOf(Address("林小梅", "mei@example.cn")),
                        to = listOf(Address("Alex", "alex@openmailbox.dev")),
                        preview = "你好",
                        receivedAt = receivedAt,
                    ),
                mailboxId = "1",
                body = RenderedBody(html = null, text = "你好，请查收。"),
            )
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = "961",
                        accountId = "acc-1",
                        threadId = "9961",
                        subject = "Unknown Sender",
                        from = emptyList(),
                        to = listOf(Address("Alex", "alex@openmailbox.dev")),
                        preview = "无发件人",
                        receivedAt = 0.0,
                    ),
                mailboxId = "1",
                body = RenderedBody(html = null, text = "正文内容"),
            )
            val settings = InMemorySettingsRepository(UserSettings(timeFormat = TimeFormatPreference.H24))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val zhQuoteStrings =
                ComposeQuoteStrings(
                    unknownSender = "未知发件人",
                    formatAttributionWithDate = { date, sender -> "在 $date，$sender 写道：" },
                    formatAttributionEarlier = { sender -> "在较早的邮件中，$sender 写道：" },
                )

            val expectedDate =
                formatFullDateTime(
                    receivedAt,
                    timeFormat = TimeFormatPreference.H24,
                    is24HourSystem = true,
                )

            val datedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = "960",
                            threadId = "9960",
                            mailboxId = "1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                    quoteStrings = zhQuoteStrings,
                )
            advanceUntilIdle()
            assertEquals(
                "在 $expectedDate，林小梅 <mei@example.cn> 写道：\n> 你好，请查收。",
                datedVm.uiState.value.quotedText,
            )

            val unknownVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = "961",
                            threadId = "9961",
                            mailboxId = "1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                    quoteStrings = zhQuoteStrings,
                )
            advanceUntilIdle()
            assertEquals(
                "在较早的邮件中，未知发件人 写道：\n> 正文内容",
                unknownVm.uiState.value.quotedText,
            )
        }

    @Test
    fun `selectFromIdentity swaps signature, replyTo, and placement unless manually edited, and respects includeSignatureOnReplies`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val primaryIdentity =
                AccountIdentity(
                    id = AccountIdentity.primaryId("acc-1"),
                    name = "Alex Rivera",
                    email = "alex@openmailbox.dev",
                    replyTo = "alex-reply@openmailbox.dev",
                    signature = "**Alex**",
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                    includeSignatureOnReplies = false,
                    isPrimary = true,
                )
            val pressIdentity =
                AccountIdentity(
                    id = "alias-press",
                    name = "Press Desk",
                    email = "press@openmailbox.dev",
                    replyTo = "media@openmailbox.dev",
                    signature = "*Press Team*",
                    signaturePlacement = SignaturePlacement.BELOW_QUOTE,
                    includeSignatureOnReplies = true,
                    isPrimary = false,
                )
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 0,
                        identities = mapOf("acc-1" to listOf(primaryIdentity, pressIdentity)),
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            // 1. NEW compose loads primary identity's signature, replyTo, and placement
            val newVm = ComposeViewModel(repo, settings, ComposeInitialParams(mode = ComposeMode.NEW), SavedStateHandle())
            advanceUntilIdle()
            assertEquals("**Alex**", newVm.uiState.value.signature)
            assertEquals(
                "alex-reply@openmailbox.dev",
                newVm.uiState.value.replyTo
                    ?.email,
            )
            assertEquals(SignaturePlacement.ABOVE_QUOTE, newVm.uiState.value.signaturePlacement)

            // 2. Switching From to press alias swaps signature, replyTo, and placement
            newVm.selectFromIdentity(Address("Press Desk", "press@openmailbox.dev"))
            assertEquals("*Press Team*", newVm.uiState.value.signature)
            assertEquals(
                "media@openmailbox.dev",
                newVm.uiState.value.replyTo
                    ?.email,
            )
            assertEquals(SignaturePlacement.BELOW_QUOTE, newVm.uiState.value.signaturePlacement)

            // 3. Switching From back to primary identity restores signature, replyTo, and placement
            newVm.selectFromIdentity(Address("Alex Rivera", "alex@openmailbox.dev"))
            assertEquals("**Alex**", newVm.uiState.value.signature)
            assertEquals(
                "alex-reply@openmailbox.dev",
                newVm.uiState.value.replyTo
                    ?.email,
            )
            assertEquals(SignaturePlacement.ABOVE_QUOTE, newVm.uiState.value.signaturePlacement)

            // 4. Sending propagates replyTo onto outgoing Draft
            newVm.updateRecipientInput(RecipientField.TO, "bob@example.com")
            newVm.commitRecipientInput(RecipientField.TO)
            newVm.updateSubject("Press release")
            newVm.updateBody("See attached.")
            newVm.send()
            // Body mentions an attachment; confirm the forgotten-attachment guard to proceed.
            newVm.confirmForgottenAttachmentPrompt()
            advanceUntilIdle()
            assertEquals(
                "alex-reply@openmailbox.dev",
                gateway.sentDrafts
                    .last()
                    .replyTo
                    ?.email,
            )

            // 5. REPLY mode omits signature when includeSignatureOnReplies = false, but applies it when switching to alias with true
            val replyVm =
                ComposeViewModel(
                    repo,
                    settings,
                    ComposeInitialParams(
                        mode = ComposeMode.REPLY,
                        replyToEmailId = "1",
                        threadId = "1",
                        mailboxId = "1",
                    ),
                    SavedStateHandle(),
                )
            advanceUntilIdle()
            assertEquals("", replyVm.uiState.value.signature)
            assertEquals(
                "alex-reply@openmailbox.dev",
                replyVm.uiState.value.replyTo
                    ?.email,
            )

            replyVm.selectFromIdentity(Address("Press Desk", "press@openmailbox.dev"))
            assertEquals("*Press Team*", replyVm.uiState.value.signature)
            assertEquals(
                "media@openmailbox.dev",
                replyVm.uiState.value.replyTo
                    ?.email,
            )
            assertEquals(SignaturePlacement.BELOW_QUOTE, replyVm.uiState.value.signaturePlacement)
        }

    @Test
    fun `send pauses on forgotten attachment cue and supports dismiss and confirm override`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, ComposeInitialParams(), SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@studio.co")
            vm.commitRecipientInput(RecipientField.TO)
            vm.updateSubject("Q4 Product Review")
            vm.updateBody("Hi Maya, please find the attached Q4 report.")

            vm.send()
            advanceUntilIdle()
            assertEquals(PendingForgottenAttachmentAction.SEND, vm.uiState.value.pendingForgottenAttachmentAction)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

            vm.dismissForgottenAttachmentPrompt()
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

            vm.send()
            assertEquals(PendingForgottenAttachmentAction.SEND, vm.uiState.value.pendingForgottenAttachmentAction)

            vm.confirmForgottenAttachmentPrompt()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
        }

    @Test
    fun `prepareScheduleSend pauses on forgotten attachment cue and confirm opens schedule sheet`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, ComposeInitialParams(), SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@studio.co")
            vm.commitRecipientInput(RecipientField.TO)
            vm.updateSubject("周报")
            vm.updateBody("请查收附件中的最新周报。")

            assertFalse(vm.prepareScheduleSend())
            assertEquals(PendingForgottenAttachmentAction.SCHEDULE_SEND, vm.uiState.value.pendingForgottenAttachmentAction)
            assertFalse(vm.uiState.value.pendingScheduleSheetOpen)

            vm.confirmForgottenAttachmentPrompt()
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertTrue(vm.uiState.value.pendingScheduleSheetOpen)

            vm.consumePendingScheduleSheetOpen()
            assertFalse(vm.uiState.value.pendingScheduleSheetOpen)
            assertTrue(vm.prepareScheduleSend(ignoreForgottenAttachment = true))
        }

    @Test
    fun `forgotten attachment guard ignores quotedText and signature`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            prefillQuotedText = "On Monday, Alice wrote:\n> Please see attached report and 请查收附件.",
                            prefillSignature = "Best,\nAlex (see attached vCard)",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "maya@studio.co")
            vm.commitRecipientInput(RecipientField.TO)
            vm.updateSubject("Re: Q4 Review")
            vm.updateBody("Sounds good, thanks!")

            assertTrue(vm.prepareScheduleSend())
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)

            vm.send()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
        }

    @Test
    fun `forgotten attachment guard is bypassed when attachments exist or staging starts`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val stagingRoot =
                java.nio.file.Files
                    .createTempDirectory("forgotten-attach-test-")
                    .toFile()
            val gate = CountDownLatch(1)
            try {
                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams = ComposeInitialParams(),
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = Dispatchers.IO,
                    )
                advanceUntilIdle()

                vm.updateRecipientInput(RecipientField.TO, "maya@studio.co")
                vm.commitRecipientInput(RecipientField.TO)
                vm.updateSubject("Report")
                vm.updateBody("Please see attached report.")

                vm.send()
                assertEquals(PendingForgottenAttachmentAction.SEND, vm.uiState.value.pendingForgottenAttachmentAction)

                vm.stagePickedSources(
                    listOf(
                        object : PickedAttachmentSource {
                            override fun queryMetadata() =
                                PickedAttachmentMetadata(
                                    filename = "report.pdf",
                                    mimeType = "application/pdf",
                                    declaredSizeBytes = 4L,
                                )

                            override fun openInputStream(): java.io.InputStream {
                                gate.await(5, TimeUnit.SECONDS)
                                return java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                            }
                        },
                    ),
                )

                assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
                assertTrue(vm.uiState.value.isStagingAttachments)

                // While staging, existing staging guard blocks send/schedule without triggering forgotten-attachment prompt.
                assertFalse(vm.prepareScheduleSend())
                assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
                vm.send()
                assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
                assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

                gate.countDown()
                val deadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < deadline && vm.uiState.value.isStagingAttachments) {
                    runCurrent()
                    Thread.sleep(10)
                }
                advanceUntilIdle()

                assertEquals(1, vm.uiState.value.attachments.size)
                assertTrue(vm.prepareScheduleSend())
                assertNull(vm.uiState.value.pendingForgottenAttachmentAction)

                vm.send()
                val sendDeadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < sendDeadline && vm.uiState.value.status !is ComposeStatus.Queued) {
                    runCurrent()
                    Thread.sleep(10)
                }
                advanceUntilIdle()
                assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
                assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            } finally {
                gate.countDown()
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `plain-text server EDIT_DRAFT hydrates signature, footer, and English or Chinese quote without duplicating on identity switch`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val primaryIdentity =
                AccountIdentity(
                    id = AccountIdentity.primaryId("acc-1"),
                    name = "Alex Rivera",
                    email = "alex@openmailbox.dev",
                    replyTo = "alex-reply@openmailbox.dev",
                    signature = "Alex Rivera\nPrimary",
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                    includeSignatureOnReplies = true,
                    isPrimary = true,
                )
            val aliasIdentity =
                AccountIdentity(
                    id = "alias-press",
                    name = "Press Desk",
                    email = "press@openmailbox.dev",
                    replyTo = "media@openmailbox.dev",
                    signature = "Press Team",
                    signaturePlacement = SignaturePlacement.BELOW_QUOTE,
                    includeSignatureOnReplies = true,
                    isPrimary = false,
                )
            val noReplySigAlias =
                AccountIdentity(
                    id = "alias-quiet",
                    name = "Quiet Alias",
                    email = "quiet@openmailbox.dev",
                    signature = "Quiet Sig",
                    includeSignatureOnReplies = false,
                    isPrimary = false,
                )
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 0,
                        identities = mapOf("acc-1" to listOf(primaryIdentity, aliasIdentity, noReplySigAlias)),
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val draftsMailbox = gateway.listMailboxes("acc-1").first { it.role == MailboxRole.DRAFTS }
            val chineseQuote = "在 2026年12月23日 14:15，Maya Chen <maya@studio.co> 写道：\n> 请查收附件。"
            gateway.saveDraft(
                Draft(
                    accountId = "acc-1",
                    to = listOf(Address("Maya", "maya@studio.co")),
                    subject = "Re: Q4 计划",
                    bodyText = "收到，明天沟通。\n\n-- \nAlex Rivera\nPrimary\n\nSent from PureMail\n\n$chineseQuote",
                    bodyHtml = null,
                    from = Address("Alex Rivera", "alex@openmailbox.dev"),
                ),
            )
            val draftThread =
                gateway
                    .listThreads(
                        scope =
                            top.xihale.puremail.core.ThreadScope
                                .Mailbox(draftsMailbox.id),
                    ).threads
                    .first()
            val savedDraftId = draftThread.latest.id

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            accountId = "acc-1",
                            draftEmailId = savedDraftId,
                            threadId = draftThread.threadId,
                            mailboxId = draftsMailbox.id,
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val loaded = vm.uiState.value
            assertEquals("收到，明天沟通。", loaded.body)
            assertEquals("Alex Rivera\nPrimary", loaded.signature)
            assertEquals(SignaturePlacement.ABOVE_QUOTE, loaded.signaturePlacement)
            assertTrue(loaded.includeSentFromFooter)
            assertEquals(chineseQuote, loaded.quotedText)

            // Sending directly must not trigger forgotten-attachment prompt from the quoted Chinese reply.
            // Switch primary -> alias -> quiet alias (reply-context) -> primary via selectAccount.
            vm.selectFromIdentity(Address("Press Desk", "press@openmailbox.dev"))
            assertEquals("Press Team", vm.uiState.value.signature)
            assertEquals(SignaturePlacement.BELOW_QUOTE, vm.uiState.value.signaturePlacement)

            // Quiet alias has includeSignatureOnReplies = false and this draft has quotedText.
            vm.selectFromIdentity(Address("Quiet Alias", "quiet@openmailbox.dev"))
            assertEquals("", vm.uiState.value.signature)

            // Switching back to primary via selectAccount restores primary signature instead of clearing it.
            vm.selectAccount("acc-1")
            assertEquals("Alex Rivera\nPrimary", vm.uiState.value.signature)
            assertEquals("收到，明天沟通。", vm.uiState.value.body)

            // Sending produces plain-text output (bodyHtml == null) with zero duplicate signatures and no false attachment prompt.
            vm.send()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            val sent = gateway.sentDrafts.last()
            assertNull(sent.bodyHtml)
            assertEquals(
                1,
                Regex("-- \\n").findAll(sent.bodyText).count(),
            )
            assertTrue(sent.bodyText.contains("Alex Rivera\nPrimary"))
            assertTrue(sent.bodyText.contains(chineseQuote))
        }

    @Test
    fun `computeFingerprint includes replyTo and signature metadata and triggers autosave resave`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val primaryIdentity =
                AccountIdentity(
                    id = AccountIdentity.primaryId("acc-1"),
                    name = "Alex Rivera",
                    email = "alex@openmailbox.dev",
                    replyTo = "reply1@openmailbox.dev",
                    signature = "Sig One",
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                    isPrimary = true,
                )
            val aliasIdentity =
                AccountIdentity(
                    id = "alias-press",
                    name = "Press Desk",
                    email = "press@openmailbox.dev",
                    replyTo = "reply2@openmailbox.dev",
                    signature = "Brand New Signature",
                    signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                    isPrimary = false,
                )
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        identities = mapOf("acc-1" to listOf(primaryIdentity, aliasIdentity)),
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    autosaveDebounceMs = 500L,
                )
            advanceUntilIdle()

            val base = vm.uiState.value
            val baseFp = vm.computeFingerprint(base)
            assertNotEquals(baseFp, vm.computeFingerprint(base.copy(replyTo = Address(null, "other@openmailbox.dev"))))
            assertNotEquals(baseFp, vm.computeFingerprint(base.copy(signature = "Updated Sig")))
            assertNotEquals(baseFp, vm.computeFingerprint(base.copy(signaturePlacement = SignaturePlacement.BELOW_QUOTE)))
            assertNotEquals(baseFp, vm.computeFingerprint(base.copy(includeSentFromFooter = !base.includeSentFromFooter)))

            // Trigger an initial autosave with body content.
            vm.updateSubject("Draft metadata test")
            vm.updateBody("Hello world")
            advanceTimeBy(600L)
            advanceUntilIdle()
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            val savesAfterInitial = gateway.savedDrafts.size
            assertTrue(savesAfterInitial >= 1)

            // Switch From identity -> autosave must detect the signature/replyTo fingerprint change and resave.
            vm.selectFromIdentity(Address("Press Desk", "press@openmailbox.dev"))
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            advanceTimeBy(600L)
            advanceUntilIdle()
            assertEquals(DraftSaveStatus.SAVED, vm.uiState.value.draftSaveStatus)
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertTrue(gateway.savedDrafts.size > savesAfterInitial)
            assertTrue(
                gateway.savedDrafts
                    .last()
                    .bodyText
                    .contains("Brand New Signature"),
            )
        }

    @Test
    fun `confirmBeforeSending gates dispatch until confirmed and preserves undo send delay`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 5,
                        confirmBeforeSending = true,
                    ),
                )
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
            vm.updateSubject("Confirmed hello")
            vm.updateBody("Please confirm before sending")

            vm.send()
            runCurrent()

            assertTrue(vm.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals(0, gateway.sentDrafts.size)
            assertNull(undoManager.activeEntry.value)

            vm.dismissSendPrompt()
            runCurrent()

            assertFalse(vm.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals(0, gateway.sentDrafts.size)
            assertNull(undoManager.activeEntry.value)

            vm.send()
            runCurrent()
            assertTrue(vm.uiState.value.pendingSendConfirmation)

            vm.confirmSendPrompt()
            runCurrent()

            assertFalse(vm.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertEquals(0, gateway.sentDrafts.size)
            assertNotNull(undoManager.activeEntry.value)
            assertEquals(5_000L, undoManager.activeEntry.value?.holdMs)

            advanceTimeBy(5_001L)
            runCurrent()
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals("Confirmed hello", gateway.sentDrafts.first().subject)
            assertNull(undoManager.activeEntry.value)
        }

    @Test
    fun `confirmForgottenAttachmentPrompt dispatches directly without trailing send confirmation`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 5,
                        confirmBeforeSending = true,
                    ),
                )
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com,")
            vm.updateSubject("Report")
            vm.updateBody("Please see the attached report.")

            vm.send()
            runCurrent()

            assertEquals(PendingForgottenAttachmentAction.SEND, vm.uiState.value.pendingForgottenAttachmentAction)
            assertFalse(vm.uiState.value.pendingSendConfirmation)
            assertEquals(0, gateway.sentDrafts.size)

            vm.confirmForgottenAttachmentPrompt()
            runCurrent()

            assertNull(vm.uiState.value.pendingForgottenAttachmentAction)
            assertFalse(vm.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Sent, vm.uiState.value.status)
            assertNotNull(undoManager.activeEntry.value)
            assertEquals(5_000L, undoManager.activeEntry.value?.holdMs)

            advanceTimeBy(5_001L)
            runCurrent()
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals("Report", gateway.sentDrafts.first().subject)
        }

    @Test
    fun `dispatchIgnoringUnresolvedPlaceholders skips trailing send confirmation while keeping forgotten attachment check`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(
                        undoSendDelaySeconds = 0,
                        confirmBeforeSending = true,
                    ),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            // Case 1: unresolved placeholder only -> Send anyway dispatches directly without pendingSendConfirmation.
            val vm1 = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()
            vm1.updateRecipientInput(RecipientField.TO, "alice@example.com,")
            vm1.updateSubject("Hello {{name}}")
            vm1.updateBody("Checking in soon.")

            vm1.send()
            runCurrent()
            assertTrue(vm1.uiState.value.pendingPlaceholderDispatch is PendingPlaceholderDispatch.Send)
            assertFalse(vm1.uiState.value.pendingSendConfirmation)

            vm1.dispatchIgnoringUnresolvedPlaceholders()
            advanceUntilIdle()
            assertNull(vm1.uiState.value.pendingPlaceholderDispatch)
            assertFalse(vm1.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Queued, vm1.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)

            // Case 2: unresolved placeholder + forgotten attachment cue -> still checks forgotten attachment,
            // and confirming that dispatches directly without opening pendingSendConfirmation.
            val vm2 = ComposeViewModel(repo, settings, savedStateHandle = SavedStateHandle())
            advanceUntilIdle()
            vm2.updateRecipientInput(RecipientField.TO, "bob@example.com,")
            vm2.updateSubject("Files for {{client}}")
            vm2.updateBody("Please see the attached file.")

            vm2.send()
            runCurrent()
            assertTrue(vm2.uiState.value.pendingPlaceholderDispatch is PendingPlaceholderDispatch.Send)

            vm2.dispatchIgnoringUnresolvedPlaceholders()
            runCurrent()
            assertNull(vm2.uiState.value.pendingPlaceholderDispatch)
            assertEquals(PendingForgottenAttachmentAction.SEND, vm2.uiState.value.pendingForgottenAttachmentAction)
            assertFalse(vm2.uiState.value.pendingSendConfirmation)
            assertEquals(1, gateway.sentDrafts.size)

            vm2.confirmForgottenAttachmentPrompt()
            advanceUntilIdle()
            assertNull(vm2.uiState.value.pendingForgottenAttachmentAction)
            assertFalse(vm2.uiState.value.pendingSendConfirmation)
            assertEquals(ComposeStatus.Queued, vm2.uiState.value.status)
            assertEquals(2, gateway.sentDrafts.size)
        }

    @Test
    fun `forward as attachment stages raw eml with message rfc822 mime type and clean body`() =
        runTest(testDispatcher) {
            val cacheRoot = createTempDirectory("compose-forward-eml-test").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val emailId = "951"
                val rawSource =
                    "Received: from mx.example\r\n" +
                        "Authentication-Results: spf=pass\r\n" +
                        "DKIM-Signature: v=1; a=rsa-sha256; d=example.com\r\n" +
                        "From: Security <security@acme.example>\r\n" +
                        "Subject: Security alert: unusual sign-in attempt\r\n\r\n" +
                        "Suspicious login detected."
                gateway.seedEmail(
                    email =
                        EmailSummary(
                            id = emailId,
                            accountId = "acc-1",
                            threadId = "9951",
                            subject = "Security alert: unusual sign-in attempt",
                            from = listOf(Address("Security", "security@acme.example")),
                            to = listOf(Address("Alex", "alex@acme.example")),
                            receivedAt = 1_765_850_000_000.0,
                        ),
                    mailboxId = "1",
                    body = RenderedBody(text = "Suspicious login detected."),
                )
                val wrappedGateway =
                    object : MailCoreGateway by gateway {
                        override suspend fun saveSource(
                            emailId: String,
                            directory: String,
                        ): String {
                            val outFile = File(directory, "message-$emailId.eml")
                            outFile.parentFile?.mkdirs()
                            outFile.writeText(rawSource)
                            return outFile.absolutePath
                        }
                    }

                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo =
                    MailRepository(
                        wrappedGateway,
                        InMemorySecretStore(),
                        settings,
                        UndoManager(backgroundScope),
                        backgroundScope,
                    )
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.FORWARD_AS_ATTACHMENT,
                                replyToEmailId = emailId,
                                threadId = "9951",
                                mailboxId = "1",
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = cacheRoot,
                    )
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(ComposeStatus.Editing, state.status)
                assertNull(state.error)
                assertNull(state.errorResId)
                assertFalse(state.canRetryForwardSource)
                assertEquals("Fwd: Security alert: unusual sign-in attempt", state.subject)
                assertEquals("", state.body)
                assertNull(state.quotedText)
                assertTrue(state.to.isEmpty())
                assertTrue(state.cc.isEmpty())
                assertTrue(state.bcc.isEmpty())
                assertNull(state.inReplyToEmailId)
                assertEquals(1, state.attachments.size)

                val attachment = state.attachments.single()
                assertEquals("message/rfc822", attachment.mimeType)
                assertEquals("Security alert unusual sign-in attempt.eml", attachment.filename)
                assertTrue(File(attachment.path).isFile)
                assertEquals(rawSource, File(attachment.path).readText())
                assertTrue(ComposeAttachmentStaging.isManagedPath(attachment.path, cacheRoot))
                assertTrue(File(attachment.path).canonicalPath in ComposeAttachmentStaging.activePaths())

                vm.updateRecipientInput(RecipientField.TO, "abuse@acme.example,")
                vm.updateBody("Please review the attached phishing headers.")
                vm.send()
                advanceUntilIdle()

                assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
                assertEquals(1, gateway.sentDrafts.size)
                val sent = gateway.sentDrafts.single()
                assertNull(sent.inReplyToEmailId)
                assertEquals("Fwd: Security alert: unusual sign-in attempt", sent.subject)
                assertEquals(1, sent.attachments.size)
                assertEquals("message/rfc822", sent.attachments.single().mimeType)
                assertEquals("Security alert unusual sign-in attempt.eml", sent.attachments.single().filename)
            } finally {
                cacheRoot.deleteRecursively()
            }
        }

    @Test
    fun `buildForwardAttachmentFilename sanitizes unsafe characters and falls back to message eml`() {
        assertEquals("message.eml", buildForwardAttachmentFilename(null))
        assertEquals("message.eml", buildForwardAttachmentFilename("   "))
        assertEquals("message.eml", buildForwardAttachmentFilename("..."))
        assertEquals("etc passwd.eml", buildForwardAttachmentFilename("../etc/passwd"))
        assertEquals(
            "Security alert unusual sign-in.eml",
            buildForwardAttachmentFilename("Security alert: unusual/sign-in.eml"),
        )
    }

    @Test
    fun `forward as attachment surfaces localized error on source fetch failure and supports retry`() =
        runTest(testDispatcher) {
            val cacheRoot = createTempDirectory("compose-forward-eml-fail-test").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val emailId = "952"
                gateway.seedEmail(
                    email =
                        EmailSummary(
                            id = emailId,
                            accountId = "acc-1",
                            threadId = "9952",
                            subject = "Offline alert",
                            from = listOf(Address("Security", "security@acme.example")),
                            to = listOf(Address("Alex", "alex@acme.example")),
                            receivedAt = 1_765_850_000_000.0,
                        ),
                    mailboxId = "1",
                    body = RenderedBody(text = "Body"),
                )
                var shouldFail = true
                val wrappedGateway =
                    object : MailCoreGateway by gateway {
                        override suspend fun saveSource(
                            emailId: String,
                            directory: String,
                        ): String {
                            if (shouldFail) {
                                error("offline: raw source unavailable")
                            }
                            val outFile = File(directory, "message-$emailId.eml")
                            outFile.parentFile?.mkdirs()
                            outFile.writeText("From: security@acme.example\r\nSubject: Offline alert\r\n\r\nBody")
                            return outFile.absolutePath
                        }
                    }

                val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
                val repo =
                    MailRepository(
                        wrappedGateway,
                        InMemorySecretStore(),
                        settings,
                        UndoManager(backgroundScope),
                        backgroundScope,
                    )
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        initialParams =
                            ComposeInitialParams(
                                mode = ComposeMode.FORWARD_AS_ATTACHMENT,
                                replyToEmailId = emailId,
                                threadId = "9952",
                                mailboxId = "1",
                            ),
                        savedStateHandle = SavedStateHandle(),
                        attachmentCacheDir = cacheRoot,
                    )
                advanceUntilIdle()

                val failedState = vm.uiState.value
                assertEquals(ComposeStatus.Editing, failedState.status)
                assertEquals(R.string.compose_error_forward_source_failed, failedState.errorResId)
                assertTrue(failedState.canRetryForwardSource)
                assertTrue(failedState.attachments.isEmpty())
                val stagingSubdir = File(cacheRoot, "${ComposeAttachmentStaging.SUBDIR_FORWARD_ATTACHMENTS}/$emailId")
                assertFalse(stagingSubdir.exists())

                // Retry after connectivity returns
                shouldFail = false
                vm.retryForwardSourceAttachment()
                advanceUntilIdle()

                val recoveredState = vm.uiState.value
                assertNull(recoveredState.error)
                assertNull(recoveredState.errorResId)
                assertFalse(recoveredState.canRetryForwardSource)
                assertEquals(1, recoveredState.attachments.size)
                assertEquals("Offline alert.eml", recoveredState.attachments.single().filename)
                assertEquals("message/rfc822", recoveredState.attachments.single().mimeType)
                assertTrue(
                    File(recoveredState.attachments.single().path).canonicalPath in ComposeAttachmentStaging.activePaths(),
                )
            } finally {
                cacheRoot.deleteRecursively()
            }
        }
}
