package top.xihale.puremail.feature.inbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSwitcherTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun sampleAccount(index: Int): Account =
        Account(
            id = "acc_$index",
            email = "user$index@example.com",
            displayName = "Account $index",
            username = "user$index@example.com",
            imap = ServerEndpoint(host = "imap.example.com", port = 993, security = Security.TLS),
            smtp = ServerEndpoint(host = "smtp.example.com", port = 465, security = Security.TLS),
            color = 0L,
            authentication = Authentication.PASSWORD,
        )

    private fun sampleInbox(
        accountIndex: Int,
        unread: Int,
    ): Mailbox =
        Mailbox(
            id = "mb_inbox_$accountIndex",
            accountId = "acc_$accountIndex",
            name = "INBOX",
            depth = 0,
            role = MailboxRole.INBOX,
            selectable = true,
            totalCount = unread + 10,
            unreadCount = unread,
        )

    @Test
    fun buildAccountSwitcherTargetsReturnsSingleAccountWithoutUnifiedRow() {
        val accounts = listOf(sampleAccount(1))
        val mailboxes = listOf(sampleInbox(1, unread = 4))

        val sheetTargets = buildAccountSwitcherTargets(accounts, mailboxes, mapOf("acc_1" to "https://img/1"))
        val quickTargets = buildQuickSwitchTargets(accounts, mailboxes, mapOf("acc_1" to "https://img/1"))

        assertEquals(1, sheetTargets.size)
        val single = sheetTargets.single() as QuickSwitchTarget.AccountInbox
        assertEquals("acc_1", single.account.id)
        assertEquals(4, single.unreadCount)
        assertEquals("https://img/1", single.avatarUrl)
        assertTrue(quickTargets.isEmpty())
    }

    @Test
    fun buildAccountSwitcherTargetsIncludesUnifiedAndAllTenPlusAccounts() {
        val accounts = (1..12).map(::sampleAccount)
        val mailboxes = (1..12).map { sampleInbox(it, unread = it) }

        val targets = buildAccountSwitcherTargets(accounts, mailboxes, emptyMap())

        assertEquals(13, targets.size)
        val unified = targets.first() as QuickSwitchTarget.Unified
        assertEquals((1..12).sum(), unified.unreadCount)
        assertEquals(ThreadScope.Unified, unified.scope)

        val accountTargets = targets.drop(1).map { it as QuickSwitchTarget.AccountInbox }
        assertEquals((1..12).map { "acc_$it" }, accountTargets.map { it.account.id })
        assertEquals((1..12).toList(), accountTargets.map { it.unreadCount })
    }

    @Test
    fun buildAccountSwitcherTargetsReturnsEmptyWhenNoAccountsExist() {
        val targets = buildAccountSwitcherTargets(emptyList(), emptyList(), emptyMap())
        assertTrue(targets.isEmpty())
    }

    @Test
    fun isAccountTargetSelectedHandlesSingleAndMultiAccountScopes() {
        val unified = QuickSwitchTarget.Unified(unreadCount = 5)
        val acc1 =
            QuickSwitchTarget.AccountInbox(
                account = sampleAccount(1),
                avatarUrl = null,
                inboxMailboxId = "mb_inbox_1",
                unreadCount = 5,
            )

        // Single-account setup highlights the sole account even when scope is Unified.
        assertTrue(isAccountTargetSelected(acc1, ThreadScope.Unified, accountCount = 1))
        assertTrue(isAccountTargetSelected(acc1, ThreadScope.Mailbox("mb_inbox_1"), accountCount = 1))
        assertFalse(isAccountTargetSelected(acc1, ThreadScope.Mailbox("mb_sent_1"), accountCount = 1))

        // Multi-account setup distinguishes Unified from individual account inboxes.
        assertTrue(isAccountTargetSelected(unified, ThreadScope.Unified, accountCount = 2))
        assertFalse(isAccountTargetSelected(acc1, ThreadScope.Unified, accountCount = 2))
        assertTrue(isAccountTargetSelected(acc1, ThreadScope.Mailbox("mb_inbox_1"), accountCount = 2))
        assertFalse(isAccountTargetSelected(unified, ThreadScope.Mailbox("mb_inbox_1"), accountCount = 2))
    }

    @Test
    fun mailboxViewModelOpensAndDismissesAccountSwitcherSheetExclusively() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = MailboxViewModel(repo, settings)
            advanceUntilIdle()

            assertNull(vm.uiState.value.activeSheet)

            vm.openFiltersSheet()
            assertEquals(MailboxSheet.Filters, vm.uiState.value.activeSheet)

            vm.openAccountSwitcherSheet()
            assertEquals(MailboxSheet.AccountSwitcher, vm.uiState.value.activeSheet)

            vm.dismissSheet()
            assertNull(vm.uiState.value.activeSheet)
        }

    @Test
    fun crossAccountScopesUseUnifiedIndicatorAndAccurateTalkBackLabels() {
        assertTrue(ThreadScope.Unified.isCrossAccount)
        assertTrue(ThreadScope.UnifiedStarred.isCrossAccount)
        assertTrue(ThreadScope.UnifiedSent.isCrossAccount)
        assertTrue(ThreadScope.UnifiedDrafts.isCrossAccount)
        assertTrue(ThreadScope.UnifiedAllMail.isCrossAccount)
        assertTrue(ThreadScope.Snoozed.isCrossAccount)
        assertTrue(ThreadScope.Muted.isCrossAccount)
        assertFalse(ThreadScope.Mailbox("mb_inbox_1").isCrossAccount)

        assertEquals(R.string.drawer_unified_inbox, quickSwitchCrossAccountLabelRes(ThreadScope.Unified))
        assertEquals(R.string.inbox_cd_all_accounts, quickSwitchCrossAccountLabelRes(ThreadScope.UnifiedStarred))
        assertEquals(R.string.inbox_cd_all_accounts, quickSwitchCrossAccountLabelRes(ThreadScope.UnifiedSent))
        assertEquals(R.string.inbox_cd_all_accounts, quickSwitchCrossAccountLabelRes(ThreadScope.UnifiedDrafts))
        assertEquals(R.string.inbox_cd_all_accounts, quickSwitchCrossAccountLabelRes(ThreadScope.UnifiedAllMail))
    }
}
