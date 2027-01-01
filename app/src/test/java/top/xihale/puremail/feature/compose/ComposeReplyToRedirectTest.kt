package top.xihale.puremail.feature.compose

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.AuthStatus
import top.xihale.puremail.core.AuthVerdict
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.SenderAuth
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.thread.ReplyToMismatchLevel

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeReplyToRedirectTest {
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
    fun `reply to message with mismatched replyTo shows redirect notice and switches to From in one tap`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val mismatchedEmail =
                EmailSummary(
                    id = "email-redirect-1",
                    accountId = "acc-1",
                    threadId = "thread-redirect-1",
                    subject = "Action required: Confirm billing",
                    from = listOf(Address(name = "Billing Support", email = "billing@acme-corp.com")),
                    to = listOf(Address(email = "alex@puremail.app")),
                    replyTo = listOf(Address(email = "urgent-payouts@external-mail.net")),
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-redirect-1") {
                            listOf(mismatchedEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = mismatchedEmail.id,
                            threadId = mismatchedEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val initialState = vm.uiState.value
            assertEquals(listOf("urgent-payouts@external-mail.net"), initialState.to.map { it.email })
            val notice = initialState.replyToRedirectNotice
            assertNotNull(notice)
            assertEquals(listOf("urgent-payouts@external-mail.net"), notice!!.replyToAddresses.map { it.email })
            assertEquals(listOf("billing@acme-corp.com"), notice.originalFromAddresses.map { it.email })
            assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, notice.mismatchLevel)
            assertEquals("urgent-payouts@external-mail.net", notice.primaryMismatchedAddress?.email)
            assertEquals(0, notice.additionalMismatchCount)

            vm.switchReplyRecipientsToOriginalFrom()
            advanceUntilIdle()

            val switchedState = vm.uiState.value
            assertEquals(listOf("billing@acme-corp.com"), switchedState.to.map { it.email })
            assertNull(switchedState.replyToRedirectNotice)
        }

    @Test
    fun `reply to mailing list suppresses redirect notice`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val listEmail =
                EmailSummary(
                    id = "email-list-1",
                    accountId = "acc-1",
                    threadId = "thread-list-1",
                    subject = "Release notes",
                    from = listOf(Address(name = "Alice", email = "alice@example.org")),
                    to = listOf(Address(email = "dev@lists.example.org")),
                    replyTo = listOf(Address(email = "dev@lists.example.org")),
                    listId = "dev.lists.example.org",
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-list-1") {
                            listOf(listEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = listEmail.id,
                            threadId = listEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            assertNull(vm.uiState.value.replyToRedirectNotice)
            assertEquals(
                listOf("dev@lists.example.org"),
                vm.uiState.value.to
                    .map { it.email },
            )
        }

    @Test
    fun `reply to message with same-domain replyTo carries same-domain severity and switches to From`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val sameDomainEmail =
                EmailSummary(
                    id = "email-same-domain-1",
                    accountId = "acc-1",
                    threadId = "thread-same-domain-1",
                    subject = "Your receipt",
                    from = listOf(Address(name = "Acme Receipts", email = "noreply@acme-corp.com")),
                    to = listOf(Address(email = "alex@puremail.app")),
                    replyTo = listOf(Address(name = "Acme Support", email = "support@acme-corp.com")),
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-same-domain-1") {
                            listOf(sameDomainEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = sameDomainEmail.id,
                            threadId = sameDomainEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val notice = vm.uiState.value.replyToRedirectNotice
            assertNotNull(notice)
            assertEquals(ReplyToMismatchLevel.SAME_DOMAIN, notice!!.mismatchLevel)
            assertEquals("support@acme-corp.com", notice.primaryMismatchedAddress?.email)
            assertEquals(0, notice.additionalMismatchCount)

            vm.switchReplyRecipientsToOriginalFrom()
            advanceUntilIdle()

            assertEquals(
                listOf("noreply@acme-corp.com"),
                vm.uiState.value.to
                    .map { it.email },
            )
            assertNull(vm.uiState.value.replyToRedirectNotice)
        }

    @Test
    fun `reply to message with multi-address replyTo selects external mismatched address first`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val multiReplyToEmail =
                EmailSummary(
                    id = "email-multi-replyto-1",
                    accountId = "acc-1",
                    threadId = "thread-multi-replyto-1",
                    subject = "Action required: Confirm billing",
                    from = listOf(Address(name = "Billing Support", email = "billing@acme-corp.com")),
                    to = listOf(Address(email = "alex@puremail.app")),
                    replyTo =
                        listOf(
                            Address(email = "billing@acme-corp.com"),
                            Address(email = "support@acme-corp.com"),
                            Address(email = "urgent-payouts@external-mail.net"),
                        ),
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-multi-replyto-1") {
                            listOf(multiReplyToEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = multiReplyToEmail.id,
                            threadId = multiReplyToEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val notice = vm.uiState.value.replyToRedirectNotice
            assertNotNull(notice)
            assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, notice!!.mismatchLevel)
            assertEquals("urgent-payouts@external-mail.net", notice.primaryMismatchedAddress?.email)
            assertEquals(1, notice.additionalMismatchCount)
        }

    @Test
    fun `reply to message with forged listId still shows cross-domain redirect notice`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val forgedListEmail =
                EmailSummary(
                    id = "email-forged-list-1",
                    accountId = "acc-1",
                    threadId = "thread-forged-list-1",
                    subject = "Action required: Confirm billing",
                    from = listOf(Address(name = "Billing Support", email = "billing@acme-corp.com")),
                    to = listOf(Address(email = "alex@puremail.app")),
                    replyTo = listOf(Address(email = "urgent-payouts@external-mail.net")),
                    listId = "dev.lists.example.org",
                    streamKey = "list:dev.lists.example.org",
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-forged-list-1") {
                            listOf(forgedListEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY,
                            replyToEmailId = forgedListEmail.id,
                            threadId = forgedListEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val notice = vm.uiState.value.replyToRedirectNotice
            assertNotNull(notice)
            assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, notice!!.mismatchLevel)
            assertEquals("urgent-payouts@external-mail.net", notice.primaryMismatchedAddress?.email)
        }

    @Test
    fun `reply all to mailing list with failed senderAuth still shows redirect notice`() =
        runTest(testDispatcher) {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val failedListEmail =
                EmailSummary(
                    id = "email-failed-list-1",
                    accountId = "acc-1",
                    threadId = "thread-failed-list-1",
                    subject = "Release notes",
                    from = listOf(Address(name = "Alice", email = "alice@example.org")),
                    to = listOf(Address(email = "dev@lists.example.org")),
                    replyTo = listOf(Address(email = "dev@lists.example.org")),
                    listId = "dev.lists.example.org",
                    senderAuth =
                        SenderAuth(
                            spf = AuthStatus.FAIL,
                            dkim = AuthStatus.NONE,
                            dmarc = AuthStatus.FAIL,
                            verdict = AuthVerdict.FAILED,
                        ),
                    receivedAt = 1_700_000_000_000.0,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "thread-failed-list-1") {
                            listOf(failedListEmail)
                        } else {
                            baseGateway.threadEmails(threadId, contextMailboxId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.REPLY_ALL,
                            replyToEmailId = failedListEmail.id,
                            threadId = failedListEmail.threadId,
                            mailboxId = "mb-inbox-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                )
            advanceUntilIdle()

            val notice = vm.uiState.value.replyToRedirectNotice
            assertNotNull(notice)
            assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, notice!!.mismatchLevel)
            assertEquals("dev@lists.example.org", notice.primaryMismatchedAddress?.email)
        }
}
