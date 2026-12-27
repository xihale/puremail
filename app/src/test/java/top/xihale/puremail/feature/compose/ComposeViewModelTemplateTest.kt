package top.xihale.puremail.feature.compose

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeViewModelTemplateTest {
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
    fun selectTemplate_withoutPlaceholders_insertsAtCursorFillsBlankSubjectAndUndoesInOneTap() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(signatures = mapOf("acc-1" to "Best,\nAlex")),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            val template =
                repo.createTemplate(
                    title = "Intro & Scheduling",
                    subject = "Quick intro",
                    body = "Great to connect!",
                    accountId = null,
                )
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = "acc-1",
                            sharedAttachments =
                                listOf(
                                    OutgoingAttachment(
                                        filename = "deck.pdf",
                                        mimeType = "application/pdf",
                                        path = "/tmp/deck.pdf",
                                    ),
                                ),
                        ),
                    savedStateHandle = SavedStateHandle(),
                    ioDispatcher = testDispatcher,
                    operationScope = backgroundScope,
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test"),
                )
            advanceUntilIdle()

            // Place cursor in the middle of existing body and set quoted text.
            vm.updateBodyValue(TextFieldValue(text = "Hello  world", selection = TextRange(6)))
            vm.updateQuotedText("> Original message")
            advanceUntilIdle()

            vm.openTemplatePicker()
            assertTrue(vm.uiState.value.showTemplatePicker)

            vm.selectTemplate(template)
            advanceUntilIdle()

            val afterInsert = vm.uiState.value
            assertFalse(afterInsert.showTemplatePicker)
            assertEquals("Quick intro", afterInsert.subject)
            assertEquals("Hello Great to connect! world", afterInsert.body)
            assertEquals(TextRange(6 + "Great to connect!".length), afterInsert.bodyValue.selection)
            assertTrue(afterInsert.canUndoBody)
            // Attachments, signature, and quoted text must remain intact.
            assertEquals(1, afterInsert.attachments.size)
            assertEquals("Best,\nAlex", afterInsert.signature)
            assertEquals("> Original message", afterInsert.quotedText)
            // Usage count incremented.
            val refreshed = repo.listTemplates(null).first { it.id == template.id }
            assertEquals(1L, refreshed.usageCount)

            // Autosave debounce triggers draft save.
            advanceTimeBy(3_000L)
            advanceUntilIdle()
            assertTrue(gateway.savedDrafts.isNotEmpty())

            // Undo reverts body insertion in one tap.
            vm.undoBody()
            assertEquals("Hello  world", vm.uiState.value.body)
            assertEquals(TextRange(6), vm.uiState.value.bodyValue.selection)
        }

    @Test
    fun selectTemplate_withPlaceholders_promptsFillAllowsSkipAndConfirmsNonEmptySubject() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepository = InMemorySettingsRepository(UserSettings())
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepository,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            val template =
                repo.createTemplate(
                    title = "Meeting Follow-Up",
                    subject = "Notes from {{meeting_name}}",
                    body = "Hi {{first_name}}, notes from {{meeting_name}}.",
                    accountId = null,
                )
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settingsRepository,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW, accountId = "acc-1"),
                    savedStateHandle = SavedStateHandle(),
                    ioDispatcher = testDispatcher,
                    operationScope = backgroundScope,
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test-2"),
                )
            advanceUntilIdle()

            vm.updateSubject("Existing subject")
            vm.selectTemplate(template)
            assertEquals(template, vm.uiState.value.pendingPlaceholderTemplate)

            // Fill first_name, leave meeting_name blank (skip) so it stays editable.
            vm.confirmPlaceholderValues(mapOf("first_name" to "Jordan", "meeting_name" to ""))
            assertNull(vm.uiState.value.pendingPlaceholderTemplate)
            assertNotNull(vm.uiState.value.pendingSubjectReplaceConfirmation)

            // Choose to keep current subject.
            vm.confirmSubjectReplacement(replaceSubject = false)
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingSubjectReplaceConfirmation)
            assertEquals("Existing subject", vm.uiState.value.subject)
            assertEquals("Hi Jordan, notes from {{meeting_name}}.", vm.uiState.value.body)
        }

    @Test
    fun saveAsTemplate_persistsCurrentDraftSubjectAndBody() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepository = InMemorySettingsRepository(UserSettings())
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepository,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot()
            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settingsRepository,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW, accountId = "acc-1"),
                    savedStateHandle = SavedStateHandle(),
                    ioDispatcher = testDispatcher,
                    operationScope = backgroundScope,
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test-3"),
                )
            advanceUntilIdle()

            vm.openSaveTemplateDialog()
            assertTrue(vm.uiState.value.showSaveTemplateDialog)

            vm.saveAsTemplate(
                title = "Status Update",
                subject = "Weekly status",
                body = "Hi team, here is our weekly update.",
                scopeToCurrentAccount = true,
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showSaveTemplateDialog)
            val stored = repo.listTemplates(null)
            assertEquals(1, stored.size)
            assertEquals("Status Update", stored.first().title)
            assertEquals("Weekly status", stored.first().subject)
            assertEquals("acc-1", stored.first().accountId)
        }
}
