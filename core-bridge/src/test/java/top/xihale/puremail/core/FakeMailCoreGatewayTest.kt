package top.xihale.puremail.core

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeMailCoreGatewayTest {

    @Test
    fun seedsAccountsMailboxesAndUnifiedThreads() = runTest {
        val gateway = FakeMailCoreGateway()

        val accounts = gateway.listAccounts()
        assertEquals(2, accounts.size)

        val mailboxes = gateway.listMailboxes()
        assertTrue(mailboxes.any { it.role == MailboxRole.INBOX })

        val unified = gateway.listThreads(ThreadScope.Unified)
        assertEquals(4, unified.threads.size)

        val transactions = gateway.listThreads(ThreadScope.Unified, category = Category.TRANSACTIONS)
        assertEquals(1, transactions.threads.size)
        assertEquals("Your flight receipt — SFO to ZRH", transactions.threads.first().latest.subject)
    }

    @Test
    fun setKeywordsAndMoveThreadEmitEventsAndUpdateState() = runTest {
        val gateway = FakeMailCoreGateway()

        gateway.events.test {
            gateway.setThreadKeywords(
                mailboxId = "1",
                threadId = "202",
                add = listOf(Keyword.SEEN, Keyword.FLAGGED),
            )
            val kwEvent = awaitItem()
            assertTrue(kwEvent is CoreEvent.MailboxesChanged)

            val emails = gateway.threadEmails("202", "1")
            assertTrue(emails.first().isSeen)
            assertTrue(emails.first().isFlagged)

            val relocation = gateway.moveThread("1", "202", Destination.Archive, holdMs = 5000)
            assertEquals("4", relocation.targetMailboxId)
            assertEquals(listOf("103"), relocation.emailIds)

            val moveEvent = awaitItem()
            assertTrue(moveEvent is CoreEvent.MailboxesChanged)

            val archiveThreads = gateway.listThreads(ThreadScope.Mailbox("4"))
            assertEquals(1, archiveThreads.threads.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun searchAndRemindersAndSendWorkEndToEnd() = runTest {
        val gateway = FakeMailCoreGateway()

        val hits = gateway.search("Cerulean")
        assertEquals(1, hits.size)
        assertEquals("101", hits.first().email.id)

        gateway.setReminder("101", remindAt = 1.0)
        assertEquals(listOf("101"), gateway.pendingReminders())
        val due = gateway.surfaceDueReminders()
        assertEquals(listOf("101"), due)

        val reminder = gateway.threadReminder("1", "201")
        assertTrue(reminder.reminded)

        val body = gateway.body("101")
        assertNotNull(body.html)
        assertEquals(1, body.attachments.size)

        gateway.send(
            Draft(
                accountId = "acc-1",
                to = listOf(Address("Maya", "maya@design.studio")),
                subject = "Hello",
                bodyText = "Testing native send",
            ),
        )
        assertEquals(1, gateway.sentDrafts.size)
        val sentThreads = gateway.listThreads(ThreadScope.Mailbox("2"))
        assertEquals(1, sentThreads.threads.size)
        assertFalse(gateway.sentDrafts.isEmpty())
    }

    @Test
    fun listInboxItemsCoalescesBurstsRespectsBypassAndTracksRawThreadCount() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        gateway.addAccount(
            config = AccountConfig(
                email = "dev@example.com",
                displayName = "Dev",
                username = "dev@example.com",
                imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            ),
            secret = "s",
            smtpSecret = "s",
        )
        val inbox = gateway.listMailboxes().first { it.role == MailboxRole.INBOX }
        val baseTime = 1_700_000_000_000.0
        for (i in 0 until 7) {
            gateway.seedEmail(
                mailboxId = inbox.id,
                email = Email(
                    id = "burst-$i",
                    accountId = inbox.accountId,
                    threadId = "t-burst-$i",
                    subject = "[build] Pipeline #$i finished",
                    from = listOf(Address("Build Bot", "noreply@ci.example.org")),
                    receivedAt = baseTime + i * 60_000.0,
                    preview = "Job #$i completed in 42s",
                    category = Category.UPDATES,
                ),
            )
        }
        // Starred thread in the same stream must bypass bundling.
        gateway.seedEmail(
            mailboxId = inbox.id,
            email = Email(
                id = "burst-starred",
                accountId = inbox.accountId,
                threadId = "t-burst-starred",
                subject = "[build] Pipeline #99 starred",
                from = listOf(Address("Build Bot", "noreply@ci.example.org")),
                receivedAt = baseTime + 7 * 60_000.0,
                preview = "Important release build",
                category = Category.UPDATES,
                isFlagged = true,
            ),
        )

        val page = gateway.listInboxItems(
            scope = ThreadScope.Mailbox(inbox.id),
            category = Category.UPDATES,
            burstConfig = BurstBundleConfig(enabled = true),
        )
        assertEquals(8, page.rawThreadCount)
        assertEquals(2, page.items.size)
        assertTrue(page.items[0] is InboxListItem.SingleThread)
        val bundle = page.items[1] as InboxListItem.BurstBundle
        assertEquals(7, bundle.threadCount)
        assertEquals(7, bundle.unreadCount)

        val unbundled = gateway.listInboxItems(
            scope = ThreadScope.Mailbox(inbox.id),
            category = Category.UPDATES,
            burstConfig = BurstBundleConfig(
                enabled = true,
                unbundledBundleIds = listOf(bundle.bundleId),
            ),
        )
        assertEquals(8, unbundled.rawThreadCount)
        assertEquals(8, unbundled.items.size)
        assertTrue(unbundled.items.all { it is InboxListItem.SingleThread })
    }
}
