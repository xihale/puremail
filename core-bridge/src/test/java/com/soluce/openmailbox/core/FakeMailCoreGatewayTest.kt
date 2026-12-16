package com.soluce.openmailbox.core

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
}
