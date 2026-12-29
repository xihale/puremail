package top.xihale.puremail.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.InboxRuleAction
import top.xihale.puremail.core.InboxRuleCondition
import top.xihale.puremail.core.InboxRuleInput
import top.xihale.puremail.core.InboxRuleMatchMode
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.mailboxes.mailboxHierarchicalDisplayName
import top.xihale.puremail.util.UserFacingError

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

        val mailboxesById =
            mapOf(
                "mb-1" to Mailbox(id = "mb-1", accountId = "acc-1", name = "INBOX", depth = 0, role = MailboxRole.INBOX),
                "mb-2" to Mailbox(id = "mb-2", accountId = "acc-1", name = "Receipts", depth = 0),
                "mb-noselect" to Mailbox(id = "mb-noselect", accountId = "acc-1", name = "Group", depth = 0, selectable = false),
                "mb-acc2" to Mailbox(id = "mb-acc2", accountId = "acc-2", name = "Work", depth = 0),
            )

        val missingMoveFolder =
            InboxRuleDraft(
                name = "Rule",
                accountId = "acc-1",
                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.HAS_ATTACHMENT)),
                moveToFolderEnabled = true,
                moveToFolderId = "deleted-folder",
            )
        assertEquals(
            InboxRuleValidationError.MISSING_MOVE_FOLDER,
            missingMoveFolder.validate(mailboxesById = mailboxesById, accountCount = 2),
        )

        val foreignFolder =
            missingMoveFolder.copy(moveToFolderId = "mb-acc2")
        assertEquals(
            InboxRuleValidationError.MISSING_MOVE_FOLDER,
            foreignFolder.validate(mailboxesById = mailboxesById, accountCount = 2),
        )

        val inboxTarget =
            missingMoveFolder.copy(moveToFolderId = "mb-1")
        assertEquals(
            InboxRuleValidationError.MISSING_MOVE_FOLDER,
            inboxTarget.validate(mailboxesById = mailboxesById, accountCount = 2),
        )

        val nonSelectableTarget =
            missingMoveFolder.copy(moveToFolderId = "mb-noselect")
        assertEquals(
            InboxRuleValidationError.MISSING_MOVE_FOLDER,
            nonSelectableTarget.validate(mailboxesById = mailboxesById, accountCount = 2),
        )

        val allAccountsMultiAccountMove =
            missingMoveFolder.copy(accountId = null, moveToFolderId = "mb-2")
        assertEquals(
            InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT,
            allAccountsMultiAccountMove.validate(mailboxesById = mailboxesById, accountCount = 2),
        )

        val singleAccountUnscopedMove =
            missingMoveFolder.copy(accountId = null, moveToFolderId = "mb-2")
        assertNull(
            singleAccountUnscopedMove.validate(
                mailboxesById = mailboxesById,
                accountCount = 1,
                singleAccountId = "acc-1",
            ),
        )

        val valid =
            InboxRuleDraft(
                name = "GitHub notifications",
                accountId = "acc-1",
                conditions =
                    listOf(
                        InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, "notifications@github.com"),
                        InboxRuleConditionDraft(2, InboxRuleConditionType.HAS_ATTACHMENT),
                    ),
                moveToFolderEnabled = true,
                moveToFolderId = "mb-2",
                markAsReadEnabled = true,
            )
        assertNull(valid.validate(mailboxesById = mailboxesById, accountCount = 2))
    }

    @Test
    fun `withAccountId clears stale moveToFolderId on account switch and resolveAccountForSave binds single account`() {
        val draft =
            InboxRuleDraft(
                name = "Receipts",
                accountId = "acc-1",
                moveToFolderEnabled = true,
                moveToFolderId = "mb-acc1-receipts",
            )

        // Switching to a different account clears moveToFolderId.
        val switched = draft.withAccountId("acc-2")
        assertEquals("acc-2", switched.accountId)
        assertNull(switched.moveToFolderId)

        // Switching to All accounts clears moveToFolderId.
        val toAll = draft.withAccountId(null)
        assertNull(toAll.accountId)
        assertNull(toAll.moveToFolderId)

        // Re-selecting the same account preserves moveToFolderId.
        val same = draft.withAccountId("acc-1")
        assertEquals("acc-1", same.accountId)
        assertEquals("mb-acc1-receipts", same.moveToFolderId)

        // Single-account save resolves null accountId to the sole configured account.
        val endpoint = ServerEndpoint("imap.example.com", 993, Security.TLS)
        val soleAccount =
            Account(
                id = "acc-1",
                email = "a@example.com",
                displayName = "A",
                username = "a@example.com",
                imap = endpoint,
                smtp = endpoint,
                color = 0L,
                authentication = Authentication.PASSWORD,
            )
        val resolved = draft.copy(accountId = null).resolveAccountForSave(listOf(soleAccount))
        assertEquals("acc-1", resolved.accountId)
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
    fun `missingTargetFolder detects deleted, foreign-account, and multi-account all-accounts move targets`() {
        val mailboxesById =
            mapOf(
                "mb-inbox" to Mailbox(id = "mb-inbox", accountId = "acc-1", name = "INBOX", depth = 0, role = MailboxRole.INBOX),
                "mb-archive" to Mailbox(id = "mb-archive", accountId = "acc-1", name = "Archive", depth = 0, role = MailboxRole.ARCHIVE),
                "mb-acc2-work" to Mailbox(id = "mb-acc2-work", accountId = "acc-2", name = "Work", depth = 0),
            )

        val deletedTargetRule =
            InboxRule(
                id = "r1",
                name = "Receipts",
                accountId = "acc-1",
                enabled = true,
                priority = 0,
                matchMode = InboxRuleMatchMode.ALL,
                stopProcessing = false,
                conditions = listOf(InboxRuleCondition.SubjectContains("receipt")),
                actions = listOf(InboxRuleAction.MoveToFolder("mb-missing"), InboxRuleAction.MarkAsRead),
                createdAt = 1L,
                updatedAt = 1L,
            )

        assertTrue(deletedTargetRule.hasMissingTargetFolder(mailboxesById, accountCount = 2))
        assertEquals("mb-missing", deletedTargetRule.missingTargetFolderId(mailboxesById, accountCount = 2))

        val validRule = deletedTargetRule.copy(actions = listOf(InboxRuleAction.MoveToFolder("mb-archive")))
        assertFalse(validRule.hasMissingTargetFolder(mailboxesById, accountCount = 2))

        val foreignFolderRule = deletedTargetRule.copy(actions = listOf(InboxRuleAction.MoveToFolder("mb-acc2-work")))
        assertTrue(foreignFolderRule.hasMissingTargetFolder(mailboxesById, accountCount = 2))
        assertEquals("mb-acc2-work", foreignFolderRule.missingTargetFolderId(mailboxesById, accountCount = 2))

        val allAccountsMultiRule =
            deletedTargetRule.copy(
                accountId = null,
                actions = listOf(InboxRuleAction.MoveToFolder("mb-archive")),
            )
        assertTrue(allAccountsMultiRule.hasMissingTargetFolder(mailboxesById, accountCount = 2))
        assertFalse(allAccountsMultiRule.hasMissingTargetFolder(mailboxesById, accountCount = 1))
    }

    @Test
    fun `mailboxHierarchicalDisplayName formats localized system roles and nested paths safely`() {
        val archive = Mailbox(id = "mb-archive", accountId = "acc-1", name = "[Gmail]/All Mail", depth = 0, role = MailboxRole.ARCHIVE)
        val work = Mailbox(id = "mb-work", accountId = "acc-1", name = "Work", depth = 0)
        val receipts = Mailbox(id = "mb-receipts", accountId = "acc-1", name = "Receipts", depth = 1, parentId = "mb-work")
        val nestedArchiveChild = Mailbox(id = "mb-2026", accountId = "acc-1", name = "2026", depth = 1, parentId = "mb-archive")
        val foreignParent = Mailbox(id = "mb-foreign", accountId = "acc-2", name = "Other", depth = 0)
        val crossAccountChild = Mailbox(id = "mb-cross", accountId = "acc-1", name = "Local", depth = 1, parentId = "mb-foreign")
        val cyclicA = Mailbox(id = "mb-a", accountId = "acc-1", name = "A", depth = 0, parentId = "mb-b")
        val cyclicB = Mailbox(id = "mb-b", accountId = "acc-1", name = "B", depth = 1, parentId = "mb-a")

        val mailboxesById =
            listOf(archive, work, receipts, nestedArchiveChild, foreignParent, crossAccountChild, cyclicA, cyclicB)
                .associateBy { it.id }

        val zhRoles: (MailboxRole) -> String = { role ->
            when (role) {
                MailboxRole.ARCHIVE -> "归档"
                MailboxRole.INBOX -> "收件箱"
                else -> role.name
            }
        }

        assertEquals("归档", mailboxHierarchicalDisplayName(archive, mailboxesById, zhRoles))
        assertEquals("Work / Receipts", mailboxHierarchicalDisplayName(receipts, mailboxesById, zhRoles))
        assertEquals("归档 / 2026", mailboxHierarchicalDisplayName(nestedArchiveChild, mailboxesById, zhRoles))
        assertEquals("Local", mailboxHierarchicalDisplayName(crossAccountChild, mailboxesById, zhRoles))
        assertEquals("A / B", mailboxHierarchicalDisplayName(cyclicB, mailboxesById, zhRoles))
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

    @Test
    fun `saveAndRunRule persists updated draft before running rule`() =
        runTest(testDispatcher) {
            val callOrder = mutableListOf<String>()
            val delegate = FakeMailCoreGateway()
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun updateInboxRule(
                        id: String,
                        input: InboxRuleInput,
                    ): InboxRule {
                        callOrder += "update:${input.name}"
                        return delegate.updateInboxRule(id, input)
                    }

                    override suspend fun runInboxRule(id: String): InboxRuleRunResult {
                        callOrder += "run:$id"
                        return InboxRuleRunResult(matchedCount = 4, updatedCount = 4, movedCount = 4)
                    }
                }
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(repoScope),
                    scope = repoScope,
                )
            val viewModel = InboxRulesViewModel(repo)
            advanceUntilIdle()

            val created =
                viewModel
                    .saveRule(
                        existingRuleId = null,
                        draft =
                            InboxRuleDraft(
                                name = "Receipts",
                                conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, "stripe.com")),
                                archiveEnabled = true,
                            ),
                    ).getOrThrow()
                    .first

            val editedDraft =
                InboxRuleDraft.fromRule(created).copy(
                    name = "Stripe Receipts",
                    markAsReadEnabled = true,
                )
            val (saved, runResult) = viewModel.saveAndRunRule(created.id, editedDraft).getOrThrow()

            assertEquals("Stripe Receipts", saved.name)
            assertTrue(saved.actions.contains(InboxRuleAction.MarkAsRead))
            assertEquals(4, runResult.matchedCount)
            assertEquals(listOf("update:Stripe Receipts", "run:${created.id}"), callOrder)
            assertFalse(viewModel.uiState.value.isSaving)
            assertFalse(viewModel.uiState.value.isRunning)
        }

    @Test
    fun `saveAndRunRule aborts before running when update fails and emits mapped error`() =
        runTest(testDispatcher) {
            var runCalled = false
            val delegate = FakeMailCoreGateway()
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun updateInboxRule(
                        id: String,
                        input: InboxRuleInput,
                    ): InboxRule = throw MailCoreException.Storage("storage: disk full token=secret123")

                    override suspend fun runInboxRule(id: String): InboxRuleRunResult {
                        runCalled = true
                        return InboxRuleRunResult()
                    }
                }
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(repoScope),
                    scope = repoScope,
                )
            val viewModel = InboxRulesViewModel(repo)
            advanceUntilIdle()

            val errors = mutableListOf<UserFacingError>()
            val collector = launch { viewModel.errors.collect { errors += it } }
            advanceUntilIdle()

            val validDraft =
                InboxRuleDraft(
                    name = "Updated",
                    conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.HAS_ATTACHMENT)),
                    archiveEnabled = true,
                )
            val result = viewModel.saveAndRunRule("rule-1", validDraft)
            advanceUntilIdle()

            assertTrue(result.isFailure)
            assertFalse(runCalled)
            assertEquals(listOf(R.string.error_storage), errors.map { it.messageRes })
            assertTrue(errors.first().formatArgs.isEmpty())
            assertFalse(
                errors
                    .first()
                    .diagnosticDetail
                    .orEmpty()
                    .contains("secret123"),
            )

            collector.cancel()
        }

    @Test
    fun `all rule operations map failures through UserFacingErrorMapper and emit reorder resync`() =
        runTest(testDispatcher) {
            val delegate = FakeMailCoreGateway()
            var listError: Throwable? = null
            var createError: Throwable? = null
            var toggleError: Throwable? = null
            var reorderError: Throwable? = null
            var runError: Throwable? = null
            var runAllError: Throwable? = null
            var deleteError: Throwable? = null
            var undoError: Throwable? = null

            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listInboxRules(accountId: String?): List<InboxRule> = listError?.let { throw it } ?: delegate.listInboxRules(accountId)

                    override suspend fun createInboxRule(input: InboxRuleInput): InboxRule = createError?.let { throw it } ?: delegate.createInboxRule(input)

                    override suspend fun setInboxRuleEnabled(
                        id: String,
                        enabled: Boolean,
                    ): InboxRule = toggleError?.let { throw it } ?: delegate.setInboxRuleEnabled(id, enabled)

                    override suspend fun reorderInboxRules(orderedIds: List<String>): List<InboxRule> = reorderError?.let { throw it } ?: delegate.reorderInboxRules(orderedIds)

                    override suspend fun runInboxRule(id: String): InboxRuleRunResult = runError?.let { throw it } ?: delegate.runInboxRule(id)

                    override suspend fun runAllInboxRules(): InboxRuleRunResult = runAllError?.let { throw it } ?: delegate.runAllInboxRules()

                    override suspend fun deleteInboxRule(id: String): Boolean = deleteError?.let { throw it } ?: delegate.deleteInboxRule(id)

                    override suspend fun undoInboxRuleRun(entries: List<InboxRuleUndoEntry>): Int = undoError?.let { throw it } ?: delegate.undoInboxRuleRun(entries)
                }

            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(repoScope),
                    scope = repoScope,
                )
            val viewModel = InboxRulesViewModel(repo)
            advanceUntilIdle()

            val errors = mutableListOf<UserFacingError>()
            var reorderFailureCount = 0
            val errorCollector = launch { viewModel.errors.collect { errors += it } }
            val reorderCollector = launch { viewModel.reorderFailedEvents.collect { reorderFailureCount++ } }
            advanceUntilIdle()

            listError = IllegalStateException("raw refresh error")
            viewModel.refresh()
            advanceUntilIdle()

            toggleError = IllegalStateException("raw toggle error")
            viewModel.toggleRule("r1", enabled = false)
            advanceUntilIdle()

            reorderError = IllegalStateException("raw reorder error")
            viewModel.reorderRules(listOf("r2", "r1"))
            advanceUntilIdle()

            runAllError = MailCoreException.Server("server: imap error")
            assertTrue(viewModel.runAllRules().isFailure)

            runError = IllegalStateException("raw run error")
            assertTrue(viewModel.runRule("r1").isFailure)

            deleteError = IllegalStateException("raw delete error")
            assertTrue(viewModel.deleteRule("r1").isFailure)

            undoError = MailCoreException.Auth()
            assertTrue(viewModel.undoRuleRun(emptyList()).isFailure)

            createError = MailCoreException.Network("network: offline")
            val draft =
                InboxRuleDraft(
                    name = "Alerts",
                    conditions = listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.HAS_ATTACHMENT)),
                    archiveEnabled = true,
                )
            assertTrue(viewModel.saveRule(existingRuleId = null, draft = draft).isFailure)
            advanceUntilIdle()

            assertEquals(1, reorderFailureCount)
            assertEquals(
                listOf(
                    R.string.inbox_rules_load_failed,
                    R.string.inbox_rules_toggle_failed,
                    R.string.inbox_rules_reorder_failed,
                    R.string.error_server,
                    R.string.inbox_rules_run_failed,
                    R.string.inbox_rules_delete_failed,
                    R.string.error_auth,
                    R.string.error_network,
                ),
                errors.map { it.messageRes },
            )
            assertTrue(errors.all { it.formatArgs.isEmpty() })

            errorCollector.cancel()
            reorderCollector.cancel()
        }
}
