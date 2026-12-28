package top.xihale.puremail.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.InboxRuleAction
import top.xihale.puremail.core.InboxRuleCondition
import top.xihale.puremail.core.InboxRuleMatchMode
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InboxRulesViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repoScope: CoroutineScope
    private lateinit var gateway: FakeMailCoreGateway
    private lateinit var mailRepository: MailRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repoScope = CoroutineScope(SupervisorJob() + testDispatcher)
        gateway = FakeMailCoreGateway()
        mailRepository =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = InMemorySettingsRepository(),
                undoManager = UndoManager(repoScope),
                scope = repoScope,
            )
    }

    @After
    fun tearDown() {
        repoScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `draft validation rejects empty name, invalid conditions, missing move folder, and empty actions`() {
        val emptyName =
            InboxRuleDraft(
                name = "   ",
                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, "github.com")),
                archiveEnabled = true,
            )
        assertEquals(InboxRuleValidationError.EMPTY_NAME, emptyName.validate())

        val blankCondition =
            InboxRuleDraft(
                name = "Rule",
                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.SUBJECT_CONTAINS, "  ")),
                archiveEnabled = true,
            )
        assertEquals(InboxRuleValidationError.NO_VALID_CONDITIONS, blankCondition.validate())

        val noActions =
            InboxRuleDraft(
                name = "Rule",
                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.HAS_ATTACHMENT)),
            )
        assertEquals(InboxRuleValidationError.NO_ACTIONS, noActions.validate())

        val missingMoveFolder =
            InboxRuleDraft(
                name = "Rule",
                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.HAS_ATTACHMENT)),
                moveToFolderEnabled = true,
                moveToFolderId = "deleted-folder",
            )
        assertEquals(
            InboxRuleValidationError.MISSING_MOVE_FOLDER,
            missingMoveFolder.validate(availableMailboxIds = setOf("mb-1", "mb-2")),
        )

        val valid =
            InboxRuleDraft(
                name = "GitHub notifications",
                conditions =
                    listOf(
                        InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, "notifications@github.com"),
                        InboxRuleConditionDraft(2, InboxRuleConditionType.HAS_ATTACHMENT),
                    ),
                moveToFolderEnabled = true,
                moveToFolderId = "mb-2",
                markAsReadEnabled = true,
            )
        assertNull(valid.validate(availableMailboxIds = setOf("mb-1", "mb-2")))
    }

    @Test
    fun `fromMessagePrefill strips reply and forward prefixes and populates conditions`() {
        val draft =
            InboxRuleDraft.fromMessagePrefill(
                accountId = "acc-1",
                senderEmail = "billing@stripe.com",
                subject = "Re: Fwd: Monthly Invoice #42",
                hasAttachment = true,
            )

        assertEquals("billing@stripe.com", draft.name)
        assertEquals("acc-1", draft.accountId)
        assertEquals(2, draft.conditions.size)
        assertEquals(InboxRuleConditionType.FROM_EQUALS, draft.conditions[0].type)
        assertEquals("billing@stripe.com", draft.conditions[0].value)
        assertEquals(InboxRuleConditionType.SUBJECT_CONTAINS, draft.conditions[1].type)
        assertEquals("Monthly Invoice #42", draft.conditions[1].value)

        val attachmentOnly =
            InboxRuleDraft.fromMessagePrefill(
                accountId = null,
                senderEmail = null,
                subject = "   ",
                hasAttachment = true,
            )
        assertEquals(1, attachmentOnly.conditions.size)
        assertEquals(InboxRuleConditionType.HAS_ATTACHMENT, attachmentOnly.conditions[0].type)
    }

    @Test
    fun `missingTargetFolder detects deleted move targets`() {
        val rule =
            InboxRule(
                id = "r1",
                name = "Receipts",
                accountId = null,
                enabled = true,
                priority = 0,
                matchMode = InboxRuleMatchMode.ALL,
                stopProcessing = false,
                conditions = listOf(InboxRuleCondition.SubjectContains("receipt")),
                actions = listOf(InboxRuleAction.MoveToFolder("mb-missing"), InboxRuleAction.MarkAsRead),
                createdAt = 1L,
                updatedAt = 1L,
            )

        assertTrue(rule.hasMissingTargetFolder(setOf("mb-inbox", "mb-archive")))
        assertEquals("mb-missing", rule.missingTargetFolderId(setOf("mb-inbox", "mb-archive")))
        assertFalse(rule.hasMissingTargetFolder(setOf("mb-inbox", "mb-missing")))
    }

    @Test
    fun `viewModel creates, updates, toggles, reorders, runs, undoes, and deletes rules`() =
        runTest(testDispatcher) {
            val viewModel = InboxRulesViewModel(mailRepository)
            advanceUntilIdle()

            val draft1 =
                InboxRuleDraft(
                    name = "GitHub",
                    conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, "github.com")),
                    markAsReadEnabled = true,
                    stopProcessing = true,
                )
            val created1 = viewModel.saveRule(existingRuleId = null, draft = draft1).getOrThrow().first
            assertEquals("GitHub", created1.name)
            assertEquals(1, mailRepository.inboxRules.value.size)

            val undoEntry =
                InboxRuleUndoEntry(
                    accountId = "acc-1",
                    emailId = "email-1",
                    originalMailboxId = "mb-inbox",
                    movedToMailboxId = "mb-archive",
                    markedRead = true,
                    starred = false,
                )
            gateway.nextInboxRuleRunResult =
                InboxRuleRunResult(
                    matchedCount = 1,
                    updatedCount = 1,
                    movedCount = 1,
                    skippedMissingFolder = false,
                    undoEntries = listOf(undoEntry),
                )

            val draft2 =
                InboxRuleDraft(
                    name = "Receipts",
                    conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.SUBJECT_CONTAINS, "invoice")),
                    archiveEnabled = true,
                    runOnExistingWhenSaved = true,
                )
            val (created2, runOnCreateResult) = viewModel.saveRule(existingRuleId = null, draft = draft2).getOrThrow()
            assertNotNull(runOnCreateResult)
            assertEquals(1, runOnCreateResult?.matchedCount)
            assertEquals(listOf(created1.id, created2.id), mailRepository.inboxRules.value.map { it.id })

            // Reorder rules
            viewModel.reorderRules(listOf(created2.id, created1.id))
            advanceUntilIdle()
            assertEquals(listOf(created2.id, created1.id), mailRepository.inboxRules.value.map { it.id })

            // Toggle enabled state
            viewModel.toggleRule(created2.id, enabled = false)
            advanceUntilIdle()
            assertFalse(
                mailRepository.inboxRules.value
                    .first { it.id == created2.id }
                    .enabled,
            )

            // Update rule
            val updatedDraft =
                InboxRuleDraft.fromRule(created1).copy(
                    name = "GitHub Alerts",
                    starEnabled = true,
                )
            val updated = viewModel.saveRule(existingRuleId = created1.id, draft = updatedDraft).getOrThrow().first
            assertEquals("GitHub Alerts", updated.name)
            assertTrue(updated.actions.contains(InboxRuleAction.Star))

            // Run all & Undo
            val runAll = viewModel.runAllRules().getOrThrow()
            assertEquals(1, runAll.matchedCount)
            val undone = viewModel.undoRuleRun(runAll.undoEntries).getOrThrow()
            assertEquals(1, undone)
            assertEquals(listOf(undoEntry), gateway.undoneInboxRuleEntries)

            // Delete rule
            assertTrue(viewModel.deleteRule(created2.id).getOrThrow())
            assertEquals(listOf(created1.id), mailRepository.inboxRules.value.map { it.id })
        }

    @Test
    fun `factory creates InboxRulesViewModel for matching class`() =
        runTest(testDispatcher) {
            val factory = InboxRulesViewModel.factory(mailRepository)

            val viewModel = factory.create(InboxRulesViewModel::class.java, CreationExtras.Empty)
            advanceUntilIdle()

            assertEquals(InboxRulesViewModel::class.java, viewModel::class.java)
            assertEquals(emptyList<InboxRule>(), viewModel.uiState.value.rules)
        }

    @Test
    fun `factory throws IllegalArgumentException for unrelated ViewModel class`() {
        class OtherViewModel : ViewModel()

        val factory = InboxRulesViewModel.factory(mailRepository)

        assertThrows(IllegalArgumentException::class.java) {
            factory.create(OtherViewModel::class.java, CreationExtras.Empty)
        }
    }
}
