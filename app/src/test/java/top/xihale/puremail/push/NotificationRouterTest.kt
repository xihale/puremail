package top.xihale.puremail.push

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.SendingSignals
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings

class NotificationRouterTest {
    private fun automatedMessage(
        id: String,
        subject: String,
        receivedAt: Double,
    ): NewMessage =
        NewMessage(
            mailboxId = "1",
            category = Category.UPDATES,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = "acc-1",
                    from = listOf(Address(name = "CI Bot", email = "ci@alerts.example.test")),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = "Build notification $id",
                    receivedAt = receivedAt,
                ),
            listId = "<ci.example.test>",
            streamKey = "list:ci.example.test",
            signals = SendingSignals(automated = true, bulk = true),
        )

    @Test
    fun coalescedBurstSubjectsSurviveRouterRestartAndResetOnNewWindow() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settingsRepo =
                InMemorySettingsRepository(
                    UserSettings(
                        notificationsEnabled = true,
                        notificationCategories = setOf(Category.PRIMARY, Category.UPDATES),
                        notificationBurstWindowMinutes = 15,
                    ),
                )
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settingsRepo,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )

            var nowMs = 1_700_000_000_000L
            val postedBursts = mutableListOf<Pair<NotificationDecision.CoalesceSummary, List<String>>>()

            fun createRouter() =
                NotificationRouter(
                    mailRepository = repo,
                    settingsRepository = settingsRepo,
                    hasNotificationPermission = { true },
                    postRoutedMessage = { _, _, _, _ -> false },
                    postCoalescedStream = { _, _, _, decision, recentLines, _ ->
                        postedBursts += decision to recentLines
                    },
                    scheduleDigest = {},
                    nowMsProvider = { nowMs },
                )

            // First router instance processes 4 messages in the same burst window.
            val routerBeforeRestart = createRouter()
            val batch1 =
                (1..4).map { idx ->
                    automatedMessage(id = "e-$idx", subject = "Build #$idx", receivedAt = (nowMs + idx * 1000).toDouble())
                }
            gateway.seedPendingNewMail("acc-1", batch1)
            gateway.takeNewMail("acc-1")
            routerBeforeRestart.processPendingNotifications("acc-1")

            assertEquals(4, postedBursts.size)
            assertTrue(postedBursts[0].first.isInitialAlert)
            assertFalse(postedBursts[1].first.isInitialAlert)
            assertEquals(listOf("Build #4", "Build #3", "Build #2", "Build #1"), postedBursts.last().second)

            // Simulate process death by constructing a brand-new NotificationRouter backed by the same repo/store.
            nowMs += 60_000L
            val routerAfterRestart = createRouter()
            val batch2 =
                (5..7).map { idx ->
                    automatedMessage(id = "e-$idx", subject = "Build #$idx", receivedAt = (nowMs + idx * 1000).toDouble())
                }
            gateway.seedPendingNewMail("acc-1", batch2)
            gateway.takeNewMail("acc-1")
            routerAfterRestart.processPendingNotifications("acc-1")

            assertEquals(7, postedBursts.size)
            assertFalse(postedBursts.last().first.isInitialAlert)
            assertEquals(
                listOf("Build #7", "Build #6", "Build #5", "Build #4", "Build #3", "Build #2"),
                postedBursts.last().second,
            )
            val persistedState = repo.streamNotificationState("acc-1", "list:ci.example.test")!!
            assertEquals(
                listOf("Build #7", "Build #6", "Build #5", "Build #4", "Build #3", "Build #2"),
                persistedState.recentSubjects,
            )
            assertEquals(listOf("e-1", "e-2", "e-3", "e-4", "e-5", "e-6", "e-7"), persistedState.burstEmailIds)

            // Advance past the 15-minute burst window -> new burst window resets subjects and burstEmailIds.
            nowMs += 20 * 60_000L
            val batch3 = listOf(automatedMessage(id = "e-8", subject = "Fresh Build #8", receivedAt = nowMs.toDouble()))
            gateway.seedPendingNewMail("acc-1", batch3)
            gateway.takeNewMail("acc-1")
            routerAfterRestart.processPendingNotifications("acc-1")

            assertEquals(8, postedBursts.size)
            assertTrue(postedBursts.last().first.isInitialAlert)
            assertEquals(listOf("Fresh Build #8"), postedBursts.last().second)
            val resetState = repo.streamNotificationState("acc-1", "list:ci.example.test")!!
            assertEquals(listOf("Fresh Build #8"), resetState.recentSubjects)
            assertEquals(listOf("e-8"), resetState.burstEmailIds)
        }
}
