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

    @Test
    fun send_withUnresolvedUnicodeAndAsciiPlaceholders_interceptsSupportsPartialFillAndSends() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepository = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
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
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test-4"),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "lin.wei@studio.cn")
            vm.updateSubject("Notes from {{会议主题}}")
            vm.updateBodyValue(TextFieldValue("Hi {{first_name}}, thanks for joining {{会议主题}}. {id}"))
            vm.updateQuotedText("> Original message with {{quoted_only_token}}")

            vm.send()
            advanceUntilIdle()

            // Must intercept instead of sending, and must not scan quotedText or single braces.
            assertEquals(0, gateway.sentDrafts.size)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals(
                PendingPlaceholderDispatch.Send(listOf("会议主题", "first_name")),
                vm.uiState.value.pendingPlaceholderDispatch,
            )

            // Partial fill substitutes entered token and keeps only the remaining blank token open.
            vm.confirmUnresolvedPlaceholders(mapOf("first_name" to "Lin", "会议主题" to "   "))
            advanceUntilIdle()

            assertEquals(0, gateway.sentDrafts.size)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals("Notes from {{会议主题}}", vm.uiState.value.subject)
            assertEquals("Hi Lin, thanks for joining {{会议主题}}. {id}", vm.uiState.value.body)
            assertEquals(
                PendingPlaceholderDispatch.Send(listOf("会议主题")),
                vm.uiState.value.pendingPlaceholderDispatch,
            )

            // Fill remaining token -> substitutes subject and body and dispatches immediately.
            vm.confirmUnresolvedPlaceholders(mapOf("会议主题" to "Q3 规划"))
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPlaceholderDispatch)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)
            val sent = gateway.sentDrafts.single()
            assertEquals("Notes from Q3 规划", sent.subject)
            assertTrue(sent.bodyText.contains("Hi Lin, thanks for joining Q3 规划. {id}"))
        }

    @Test
    fun send_anyway_dispatchesDraftVerbatimWithoutModifyingTokens() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepository = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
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
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test-5"),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "dev@puremail.io")
            vm.updateSubject("Template syntax")
            vm.updateBodyValue(TextFieldValue("Use {{variable}} in Handlebars."))

            vm.send()
            advanceUntilIdle()
            assertEquals(
                PendingPlaceholderDispatch.Send(listOf("variable")),
                vm.uiState.value.pendingPlaceholderDispatch,
            )

            vm.dispatchIgnoringUnresolvedPlaceholders()
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPlaceholderDispatch)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            assertEquals(1, gateway.sentDrafts.size)
            assertEquals(
                "Use {{variable}} in Handlebars.",
                gateway.sentDrafts
                    .single()
                    .bodyText
                    .trim(),
            )
        }

    @Test
    fun scheduleSend_andPrepareScheduleSend_interceptUnresolvedPlaceholdersAndPreserveTimestamp() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settingsRepository = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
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
                    attachmentCacheDir = File(System.getProperty("java.io.tmpdir"), "compose-tpl-test-6"),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "lin.wei@studio.cn")
            vm.updateSubject("Follow-up on {{占位符}}")
            vm.updateBodyValue(TextFieldValue("Hi {{prénom}}, see you soon."))

            // 1. prepareScheduleSend intercepts and returns false so ScheduleSendSheet doesn't open yet.
            assertFalse(vm.prepareScheduleSend())
            assertEquals(
                PendingPlaceholderDispatch.Schedule(
                    placeholders = listOf("占位符", "prénom"),
                    scheduledAtMillis = null,
                ),
                vm.uiState.value.pendingPlaceholderDispatch,
            )

            // Schedule anyway opens the schedule sheet and grants a one-shot bypass for the exact draft.
            vm.dispatchIgnoringUnresolvedPlaceholders()
            assertNull(vm.uiState.value.pendingPlaceholderDispatch)
            assertTrue(vm.uiState.value.pendingScheduleSheetOpen)
            vm.consumePendingScheduleSheetOpen()
            assertFalse(vm.uiState.value.pendingScheduleSheetOpen)

            // Canceling the schedule sheet revokes the one-shot bypass so direct scheduleSend still guards.
            vm.clearSchedulePlaceholderBypass()

            val scheduledAt = System.currentTimeMillis() + 3_600_000L
            vm.scheduleSend(scheduledAt)
            advanceUntilIdle()

            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)
            assertEquals(
                PendingPlaceholderDispatch.Schedule(
                    placeholders = listOf("占位符", "prénom"),
                    scheduledAtMillis = scheduledAt,
                ),
                vm.uiState.value.pendingPlaceholderDispatch,
            )

            // Filling all placeholders preserves scheduledAtMillis and schedules immediately.
            vm.confirmUnresolvedPlaceholders(mapOf("占位符" to "设计评审", "prénom" to "Chloé"))
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPlaceholderDispatch)
            assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
            assertEquals("Follow-up on 设计评审", vm.uiState.value.subject)
            assertEquals("Hi Chloé, see you soon.", vm.uiState.value.body)
        }
}
