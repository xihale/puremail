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
    fun seedsAccountsMailboxesAndUnifiedThreads() =
        runTest {
            val gateway = FakeMailCoreGateway()

            val accounts = gateway.listAccounts()
            assertEquals(2, accounts.size)

            val mailboxes = gateway.listMailboxes()
            assertTrue(mailboxes.any { it.role == MailboxRole.INBOX })

            val unified = gateway.listThreads(ThreadScope.Unified)
            assertEquals(4, unified.threads.size)

            val transactions = gateway.listThreads(ThreadScope.Unified, category = Category.TRANSACTIONS)
            assertEquals(1, transactions.threads.size)
            assertEquals(
                "Your flight receipt — SFO to ZRH",
                transactions.threads
                    .first()
                    .latest.subject,
            )
        }

    @Test
    fun setKeywordsAndMoveThreadEmitEventsAndUpdateState() =
        runTest {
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
    fun searchAndRemindersAndSendWorkEndToEnd() =
        runTest {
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

            assertEquals(Category.PRIMARY, gateway.threadCategory("1", "201"))
            assertEquals(Category.TRANSACTIONS, gateway.threadCategory("1", "202"))
            assertEquals(Category.UPDATES, gateway.threadCategory("1", "203"))
            assertEquals(null, gateway.threadCategory("1", "99999"))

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
    fun listInboxItemsCoalescesBurstsRespectsBypassAndTracksRawThreadCount() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            gateway.addAccount(
                config =
                    AccountConfig(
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
                    category = Category.UPDATES,
                    email =
                        EmailSummary(
                            id = "burst-$i",
                            accountId = inbox.accountId,
                            threadId = "t-burst-$i",
                            subject = "[build] Pipeline #$i finished",
                            from = listOf(Address("Build Bot", "noreply@ci.example.org")),
                            receivedAt = baseTime + i * 60_000.0,
                            preview = "Job #$i completed in 42s",
                        ),
                )
            }
            // Starred thread in the same stream must bypass bundling.
            gateway.seedEmail(
                mailboxId = inbox.id,
                category = Category.UPDATES,
                email =
                    EmailSummary(
                        id = "burst-starred",
                        accountId = inbox.accountId,
                        threadId = "t-burst-starred",
                        subject = "[build] Pipeline #99 starred",
                        from = listOf(Address("Build Bot", "noreply@ci.example.org")),
                        receivedAt = baseTime + 7 * 60_000.0,
                        preview = "Important release build",
                        isFlagged = true,
                    ),
            )

            val page =
                gateway.listInboxItems(
                    scope = ThreadScope.Mailbox(inbox.id),
                    category = Category.UPDATES,
                    config = BurstBundleConfig(),
                )
            assertEquals(8, page.rawThreadCount)
            assertEquals(2, page.items.size)
            assertTrue(page.items[0] is InboxListItem.SingleThread)
            val bundle = page.items[1] as InboxListItem.BurstBundle
            assertEquals(7, bundle.threadCount)
            assertEquals(7, bundle.unreadCount)

            val unbundled =
                gateway.listInboxItems(
                    scope = ThreadScope.Mailbox(inbox.id),
                    category = Category.UPDATES,
                    config =
                        BurstBundleConfig(
                            unbundledBundleIds = listOf(bundle.bundleId),
                        ),
                )
            assertEquals(8, unbundled.rawThreadCount)
            assertEquals(8, unbundled.items.size)
            assertTrue(unbundled.items.all { it is InboxListItem.SingleThread })

            // Canonical timestamp-free streamUnbundleKey must also suppress getBurstBundle
            val canonicalKey =
                BurstBundleConfig.streamUnbundleKey(
                    accountId = inbox.accountId,
                    mailboxId = inbox.id,
                    streamKey = bundle.streamKey,
                )
            assertEquals(
                null,
                gateway.getBurstBundle(
                    accountId = inbox.accountId,
                    mailboxId = inbox.id,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    config = BurstBundleConfig(unbundledBundleIds = listOf(canonicalKey)),
                ),
            )

            // Account-scoped InstantStreamRule suppresses only the matching account
            assertEquals(
                null,
                gateway.getBurstBundle(
                    accountId = inbox.accountId,
                    mailboxId = inbox.id,
                    streamKey = bundle.streamKey,
                    bundleId = bundle.bundleId,
                    config =
                        BurstBundleConfig(
                            instantStreamRules =
                                listOf(
                                    InstantStreamRule(
                                        accountId = inbox.accountId,
                                        streamKey = bundle.streamKey,
                                    ),
                                ),
                        ),
                ),
            )
            assertEquals(
                bundle.bundleId,
                gateway
                    .getBurstBundle(
                        accountId = inbox.accountId,
                        mailboxId = inbox.id,
                        streamKey = bundle.streamKey,
                        bundleId = bundle.bundleId,
                        config =
                            BurstBundleConfig(
                                instantStreamRules =
                                    listOf(
                                        InstantStreamRule(
                                            accountId = "other-account",
                                            streamKey = bundle.streamKey,
                                        ),
                                    ),
                            ),
                    )?.bundleId,
            )
        }

    @Test
    fun batchMutationsEmitOneMailboxesChangedEventAndRestoreOnUndo() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val unified = gateway.listThreads(ThreadScope.Unified).threads
            assertTrue(unified.size >= 2)
            val refs = unified.map { ThreadKey(mailboxId = it.mailboxId, threadId = it.threadId) }

            gateway.events.test {
                gateway.setThreadsKeywords(refs, add = listOf(Keyword.SEEN, Keyword.FLAGGED))
                val kwEvent = awaitItem()
                assertTrue(kwEvent is CoreEvent.MailboxesChanged)
                assertEquals(
                    refs.map { it.mailboxId }.toSet(),
                    (kwEvent as CoreEvent.MailboxesChanged).mailboxIds.toSet(),
                )
                expectNoEvents()

                val relocations = gateway.moveThreads(refs, Destination.Archive, holdMs = 5000)
                assertEquals(refs.size, relocations.size)
                val moveEvent = awaitItem()
                assertTrue(moveEvent is CoreEvent.MailboxesChanged)
                expectNoEvents()
                assertTrue(gateway.listThreads(ThreadScope.Unified).threads.isEmpty())

                val undoMoves =
                    refs.zip(relocations).asReversed().map { (ref, rel) ->
                        EmailMove(
                            emailIds = rel.emailIds,
                            fromMailboxId = rel.targetMailboxId!!,
                            destination = Destination.Mailbox(ref.mailboxId),
                        )
                    }
                gateway.moveEmailsBatch(undoMoves, holdMs = 0)
                val undoEvent = awaitItem()
                assertTrue(undoEvent is CoreEvent.MailboxesChanged)
                expectNoEvents()
                assertEquals(unified.size, gateway.listThreads(ThreadScope.Unified).threads.size)
                cancelAndIgnoreRemainingEvents()
            }
        }
}
