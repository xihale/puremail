package top.xihale.puremail.feature.inbox

import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.Destination
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Keyword
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.SavedAttachmentResult
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadPage
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.thread.BulkAttachmentExportKey
import top.xihale.puremail.feature.thread.BulkAttachmentExporter
import top.xihale.puremail.feature.thread.ThreadDisplayItem
import top.xihale.puremail.feature.thread.ThreadEvent
import top.xihale.puremail.feature.thread.ThreadTriageAction
import top.xihale.puremail.feature.thread.ThreadViewModel
import top.xihale.puremail.feature.thread.countBodyFindMatches
import top.xihale.puremail.feature.thread.extractSearchableBodyText
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createRepo(
        testScope: kotlinx.coroutines.CoroutineScope,
    ): Pair<InMemorySettingsRepository, MailRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val undoManager = UndoManager(scope = testScope, defaultHoldMs = 5_000L)
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = undoManager,
                scope = testScope,
            )
        return settings to repo
    }

    @Test
    fun loadsThreadEmailsAndBodiesAndAllowsRemoteImages() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isLoading)
            assertEquals(2, state.emails.size)
            // Unread message "101" and latest message "102" are both expanded by default.
            assertEquals(setOf("101", "102"), state.expandedEmailIds)
            assertNotNull(state.bodies["101"])
            assertNotNull(state.bodyMeta["101"])
            assertNotNull(state.bodies["102"])
            assertNotNull(state.bodyMeta["102"])
            assertTrue(
                state.bodies["101"]!!
                    .hasRemoteContent,
            )

            vm.allowRemoteImages("101")
            assertTrue("101" in vm.uiState.value.remoteImagesAllowedIds)

            vm.toggleExpand("101")
            assertFalse("101" in vm.uiState.value.expandedEmailIds)
            vm.toggleExpand("101")
            assertTrue("101" in vm.uiState.value.expandedEmailIds)
        }

    @Test
    fun unsubscribeAndCalendarInviteAndReminderPersist() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            // Thread 203 has List-Unsubscribe
            val unsubVm = ThreadViewModel(repo, settings, threadId = "203", mailboxId = "1")
            advanceUntilIdle()
            unsubVm.unsubscribe("104")
            advanceUntilIdle()
            assertTrue("104" in unsubVm.uiState.value.unsubscribedEmailIds)

            // Thread 204 has calendar invite
            val calVm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()
            calVm.answerCalendarInvite("105", "ACCEPTED")
            advanceUntilIdle()
            assertEquals("ACCEPTED", settings.settings.value.inviteAnswers["105"])

            val targetTime = 1_800_000_000_000.0
            calVm.setReminder(targetTime)
            advanceUntilIdle()
            assertEquals(targetTime, calVm.uiState.value.reminder.remindAt)

            calVm.clearReminder()
            advanceUntilIdle()
            assertEquals(null, calVm.uiState.value.reminder.remindAt)
        }

    @Test
    fun reschedulingFollowUpReminderPreservesFollowUpKind() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L),
                    scope = backgroundScope,
                )
            repo.boot()

            val initialRemindAt = 1_800_000_000_000.0
            gateway.setReminder(emailId = "105", remindAt = initialRemindAt, kind = ReminderKind.FOLLOW_UP)

            val vm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()
            assertEquals(initialRemindAt, vm.uiState.value.reminder.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, vm.uiState.value.reminder.reminderKind)

            val rescheduledAt = 1_800_086_400_000.0
            vm.setReminder(rescheduledAt)
            advanceUntilIdle()

            assertEquals(rescheduledAt, vm.uiState.value.reminder.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, vm.uiState.value.reminder.reminderKind)
            val stored = gateway.threadReminder(mailboxId = "11", threadId = "204")
            assertEquals(rescheduledAt, stored.remindAt)
            assertEquals(ReminderKind.FOLLOW_UP, stored.reminderKind)
        }

    @Test
    fun bodyFailureKeepsHeadersVisibleAndRetryRecovers() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var failBody = true
            val flakyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        if (failBody) throw RuntimeException("connect timed out")
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            val failedState = vm.uiState.value
            assertFalse(failedState.isLoading)
            assertEquals(2, failedState.emails.size)
            assertNull(failedState.errorMessage)
            assertNull(failedState.bodies["102"])
            assertNull(failedState.errorMessage)
            assertEquals(R.string.thread_error_load_body, failedState.bodyErrors["102"])
            assertFalse("102" in failedState.loadingBodyIds)

            failBody = false
            vm.retryBody("102")
            advanceUntilIdle()

            val recoveredState = vm.uiState.value
            assertNull(recoveredState.bodyErrors["102"])
            assertNotNull(recoveredState.bodies["102"])
            assertNotNull(recoveredState.bodyMeta["102"])
        }

    @Test
    fun bodyLoadTimeoutTransitionsToErrorAndRetryRecovers() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var hangBody = true
            val hangingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        if (hangBody) kotlinx.coroutines.delay(ThreadViewModel.BODY_LOAD_TIMEOUT_MS + 5_000L)
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = hangingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            val failedState = vm.uiState.value
            assertFalse(failedState.isLoading)
            assertNull(failedState.bodies["102"])
            assertEquals(R.string.thread_error_load_body, failedState.bodyErrors["102"])
            assertFalse("102" in failedState.loadingBodyIds)

            hangBody = false
            vm.retryBody("102")
            advanceUntilIdle()

            val recoveredState = vm.uiState.value
            assertNull(recoveredState.bodyErrors["102"])
            assertNotNull(recoveredState.bodies["102"])
        }

    @Test
    fun answerCalendarInviteSendsItipReplyAndPersistsOnSuccess() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()

            vm.events.test {
                vm.answerCalendarInvite("105", "ACCEPTED")
                advanceUntilIdle()

                assertEquals(ThreadEvent.ShowMessageRes(R.string.thread_invite_reply_sent), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertEquals("ACCEPTED", settings.settings.value.inviteAnswers["105"])
            assertTrue(
                vm.uiState.value.sendingInviteAnswers
                    .isEmpty(),
            )
            assertEquals(1, gateway.sentDrafts.size)

            val sent = gateway.sentDrafts.single()
            assertEquals("acc-2", sent.accountId)
            assertEquals(listOf("samir@soluce.io"), sent.to.map { it.email })
            assertEquals("Accepted: Q4 Architecture Sync", sent.subject)
            assertEquals("105", sent.inReplyToEmailId)
            assertNotNull(sent.calendar)
            assertTrue(sent.calendar!!.contains("METHOD:REPLY"))
            assertTrue(sent.calendar!!.contains("UID:q4-arch-sync-105@soluce.io"))
            assertTrue(sent.calendar!!.contains("PARTSTAT=ACCEPTED:mailto:alex.mercer@soluce.io"))
        }

    @Test
    fun answerCalendarInviteFailureLeavesLocalStateUnchangedAndEmitsError() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun send(draft: Draft): Unit = throw RuntimeException("SMTP connection refused")
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = failingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()

            vm.events.test {
                vm.answerCalendarInvite("105", "DECLINED")
                advanceUntilIdle()

                assertEquals(ThreadEvent.ShowMessageRes(R.string.thread_invite_reply_failed), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertNull(settings.settings.value.inviteAnswers["105"])
            assertTrue(
                vm.uiState.value.sendingInviteAnswers
                    .isEmpty(),
            )
        }

    @Test
    fun answerCalendarInviteMissingOrganizerDoesNotSendOrPersist() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val missingOrgGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId == "105") {
                            return delegate.body(emailId).copy(
                                calendar = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nSUMMARY:No Organizer\r\nEND:VEVENT\r\nEND:VCALENDAR",
                            )
                        }
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = missingOrgGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()

            vm.events.test {
                vm.answerCalendarInvite("105", "ACCEPTED")
                advanceUntilIdle()

                assertEquals(ThreadEvent.ShowMessageRes(R.string.thread_invite_missing_organizer), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertNull(settings.settings.value.inviteAnswers["105"])
            assertTrue(delegate.sentDrafts.isEmpty())
        }

    @Test
    fun answerCalendarInvitePreventsDuplicateInFlightSubmissions() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val sendGate = CompletableDeferred<Unit>()
            val gatedGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun send(draft: Draft) {
                        sendGate.await()
                        delegate.send(draft)
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gatedGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
            advanceUntilIdle()

            vm.answerCalendarInvite("105", "TENTATIVE")
            // Trigger a second tap while the first SMTP send is still in flight
            val secondTap = launch { vm.answerCalendarInvite("105", "DECLINED") }
            secondTap.join()

            assertEquals("TENTATIVE", vm.uiState.value.sendingInviteAnswers["105"])
            assertNull(settings.settings.value.inviteAnswers["105"])

            sendGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, delegate.sentDrafts.size)
            assertEquals("TENTATIVE", settings.settings.value.inviteAnswers["105"])
            assertTrue(
                vm.uiState.value.sendingInviteAnswers
                    .isEmpty(),
            )
        }

    @Test
    fun threadLoadFailureSetsErrorAndLoadThreadRetriesAndRecovers() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var failThreadLoad = true
            val flakyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> {
                        if (failThreadLoad) throw RuntimeException("Database busy")
                        return delegate.threadEmails(threadId, contextMailboxId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = flakyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertTrue(
                vm.uiState.value.emails
                    .isEmpty(),
            )
            assertNull(vm.uiState.value.errorMessage)
            assertEquals(R.string.thread_error_load_conversation, vm.uiState.value.errorMessageRes)

            failThreadLoad = false
            vm.loadThread()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertEquals(2, vm.uiState.value.emails.size)
            assertNull(vm.uiState.value.errorMessage)
            assertNull(vm.uiState.value.errorMessageRes)
        }

    @Test
    fun bodyNetworkFailureMapsToLocalizedNetworkError() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val offlineGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody = throw MailCoreException.Network("connection refused")
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = offlineGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(R.string.error_network, vm.uiState.value.bodyErrors["102"])
        }

    @Test
    fun preloadedInactivePageDoesNotMarkUnseenMessagesAsReadUntilSettled() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val seenMarkedEmailIds = mutableListOf<String>()
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        if (Keyword.SEEN in add) {
                            seenMarkedEmailIds.addAll(emailIds)
                        }
                        delegate.setKeywords(emailIds, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            // Thread 201 has unseen email(s); preload offscreen with initiallyActive = false
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "201",
                    mailboxId = "1",
                    initiallyActive = false,
                )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            assertTrue(
                vm.uiState.value.emails
                    .isNotEmpty(),
            )
            assertTrue("Offscreen preloaded page must not mark unseen emails as read", seenMarkedEmailIds.isEmpty())

            // Once the pager settles on this page, unseen messages are marked read
            vm.setPageActive(true)
            advanceUntilIdle()

            assertTrue(seenMarkedEmailIds.isNotEmpty())
            assertTrue(
                vm.uiState.value.emails
                    .all { it.isSeen },
            )
        }

    @Test
    fun triageActionsEmitActionCompletedEventsInsteadOfUnconditionalNavigateBack() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            vm.events.test {
                vm.markUnread()
                advanceUntilIdle()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MARK_UNREAD), awaitItem())

                vm.archive()
                advanceUntilIdle()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.ARCHIVE), awaitItem())

                vm.delete()
                advanceUntilIdle()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.DELETE), awaitItem())

                vm.moveThread(Destination.Archive)
                advanceUntilIdle()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MOVE), awaitItem())

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun exportSourceTargetsExplicitEmailIdAndDefaultsToLatestEmail() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            val exportDir =
                kotlin.io.path
                    .createTempDirectory("puremail-export-test")
                    .toFile()
            try {
                vm.events.test {
                    vm.exportSource(exportDir.absolutePath, emailId = "101")
                    assertEquals(
                        ThreadEvent.ShareSourceFile("${exportDir.absolutePath}/message-101.eml"),
                        awaitItem(),
                    )

                    vm.exportSource(exportDir.absolutePath)
                    assertEquals(
                        ThreadEvent.ShareSourceFile("${exportDir.absolutePath}/message-102.eml"),
                        awaitItem(),
                    )
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                exportDir.deleteRecursively()
            }
        }

    @Test
    fun scopeValueForUsesActualThreadCategoryAndCanonicalStreamKey() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            gateway.seedEmail(
                mailboxId = "1",
                category = top.xihale.puremail.core.Category.PROMOTIONS,
                email =
                    EmailSummary(
                        id = "promo-1",
                        accountId = "acc-1",
                        threadId = "thread-promo-1",
                        from =
                            listOf(
                                top.xihale.puremail.core
                                    .Address("Deals", "deals@shop.example.com"),
                            ),
                        subject = "Weekend Sale",
                        preview = "50% off everything",
                        receivedAt = 1_700_000_500_000.0,
                        category = top.xihale.puremail.core.Category.PROMOTIONS,
                        streamKey = "list:deals.shop.example.com",
                    ),
            )
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "thread-promo-1", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(
                "list:deals.shop.example.com",
                vm.scopeValueFor(top.xihale.puremail.core.StreamScopeKind.STREAM),
            )
            assertEquals(
                "deals@shop.example.com",
                vm.scopeValueFor(top.xihale.puremail.core.StreamScopeKind.SENDER),
            )
            assertEquals(
                "shop.example.com",
                vm.scopeValueFor(top.xihale.puremail.core.StreamScopeKind.DOMAIN),
            )
            assertEquals(
                "promotions",
                vm.scopeValueFor(top.xihale.puremail.core.StreamScopeKind.CATEGORY),
            )

            // Updating sender category updates the category scope immediately.
            vm.setSenderCategory(top.xihale.puremail.core.Category.UPDATES)
            advanceUntilIdle()
            assertEquals(
                "updates",
                vm.scopeValueFor(top.xihale.puremail.core.StreamScopeKind.CATEGORY),
            )
        }

    @Test
    fun categoryScopeValueUsesActualThreadCategoryAndUpdatesOnSetSenderCategory() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            // Thread 202 is seeded as Category.TRANSACTIONS (not prefetched into Primary cache)
            val vm = ThreadViewModel(repo, settings, threadId = "202", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(Category.TRANSACTIONS, vm.uiState.value.threadCategory)
            assertEquals("transactions", vm.scopeValueFor(StreamScopeKind.CATEGORY))

            // Re-categorizing the sender updates both uiState.threadCategory and scopeValueFor
            vm.setSenderCategory(Category.PROMOTIONS)
            advanceUntilIdle()

            assertEquals(Category.PROMOTIONS, vm.uiState.value.threadCategory)
            assertEquals("promotions", vm.scopeValueFor(StreamScopeKind.CATEGORY))
        }

    @Test
    fun categoryScopeValueResolvesFromCachedThreadPageWithoutQueryingGateway() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var listThreadsCallsAfterPrime = 0
            var counting = false
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        if (counting) listThreadsCallsAfterPrime++
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)
            // Prime cache with Updates threads (contains thread 203 in mailbox 1)
            repo.listInboxItems(scope = ThreadScope.Mailbox("1"), category = Category.UPDATES, limit = 50)
            counting = true

            val vm = ThreadViewModel(repo, settings, threadId = "203", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(0, listThreadsCallsAfterPrime)
            assertEquals(Category.UPDATES, vm.uiState.value.threadCategory)
            assertEquals("updates", vm.scopeValueFor(StreamScopeKind.CATEGORY))
        }

    @Test
    fun categoryScopeValueFallsBackToLatestEmailStreamKeyWhenThreadQueryMisses() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            delegate.seedEmail(
                email =
                    EmailSummary(
                        id = "901",
                        accountId = "acc-1",
                        threadId = "299",
                        subject = "Order shipped",
                        from = listOf(Address("Shop", "orders@shop.example")),
                        receivedAt = 1_765_850_100_000.0,
                        streamKey = "sender:orders@shop.example|transactions|auto",
                    ),
                mailboxId = "1",
                category = Category.TRANSACTIONS,
            )
            val emptyListGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage = ThreadPage(threads = emptyList(), nextCursor = null)
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = emptyListGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "299", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(Category.TRANSACTIONS, vm.uiState.value.threadCategory)
            assertEquals("transactions", vm.scopeValueFor(StreamScopeKind.CATEGORY))
        }

    @Test
    fun cacheMissThreadOpenSkipsListThreadsWhilePreservingNonPrimaryCategories() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            delegate.seedEmail(
                email =
                    EmailSummary(
                        id = "910",
                        accountId = "acc-1",
                        threadId = "310",
                        subject = "Flash sale",
                        from = listOf(Address("Deals", "deals@promo.example")),
                        receivedAt = 1_765_850_200_000.0,
                        streamKey = "sender:deals@promo.example|promotions|auto",
                    ),
                mailboxId = "1",
                category = Category.PROMOTIONS,
            )

            var listThreadsCalls = 0
            var threadCategoryCalls = 0
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls++
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun threadCategory(
                        mailboxId: String,
                        threadId: String,
                    ): Category? {
                        threadCategoryCalls++
                        return delegate.threadCategory(mailboxId, threadId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val cases =
                listOf(
                    Triple("202", Category.TRANSACTIONS, "transactions"),
                    Triple("203", Category.UPDATES, "updates"),
                    Triple("310", Category.PROMOTIONS, "promotions"),
                )
            for ((threadId, expectedCategory, expectedScope) in cases) {
                val vm = ThreadViewModel(repo, settings, threadId = threadId, mailboxId = "1")
                advanceUntilIdle()
                assertEquals(expectedCategory, vm.uiState.value.threadCategory)
                assertEquals(expectedScope, vm.scopeValueFor(StreamScopeKind.CATEGORY))
            }

            assertEquals(0, listThreadsCalls)
            assertEquals(0, threadCategoryCalls)
        }

    @Test
    fun cacheMissPrimaryEmailQueriesDirectThreadCategoryPointLookupWithoutListThreads() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            delegate.seedEmail(
                email =
                    EmailSummary(
                        id = "911",
                        accountId = "acc-1",
                        threadId = "311",
                        subject = "Recategorized thread",
                        from = listOf(Address("Recat", "recat@example.org")),
                        receivedAt = 1_765_850_300_000.0,
                        category = Category.PRIMARY,
                    ),
                mailboxId = "1",
                category = Category.PRIMARY,
            )

            var listThreadsCalls = 0
            var threadCategoryCalls = 0
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls++
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun threadCategory(
                        mailboxId: String,
                        threadId: String,
                    ): Category? {
                        threadCategoryCalls++
                        return if (mailboxId == "1" && threadId == "311") {
                            Category.UPDATES
                        } else {
                            delegate.threadCategory(mailboxId, threadId)
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "311", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(0, listThreadsCalls)
            assertEquals(1, threadCategoryCalls)
            assertEquals(Category.UPDATES, vm.uiState.value.threadCategory)
            assertEquals("updates", vm.scopeValueFor(StreamScopeKind.CATEGORY))
        }

    @Test
    fun cacheMissEmptyEmailsAndMissingThreadCategoryFallsBackToPrimary() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            var listThreadsCalls = 0
            var threadCategoryCalls = 0
            val trackingGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun listThreads(
                        scope: ThreadScope,
                        filter: ThreadFilter,
                        category: Category?,
                        cursor: String?,
                        limit: Int,
                        groupByThread: Boolean,
                    ): ThreadPage {
                        listThreadsCalls++
                        return delegate.listThreads(scope, filter, category, cursor, limit)
                    }

                    override suspend fun threadCategory(
                        mailboxId: String,
                        threadId: String,
                    ): Category? {
                        threadCategoryCalls++
                        return delegate.threadCategory(mailboxId, threadId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = trackingGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "99999", mailboxId = "1")
            advanceUntilIdle()

            assertEquals(0, listThreadsCalls)
            assertEquals(1, threadCategoryCalls)
            assertEquals(emptyList<EmailSummary>(), vm.uiState.value.emails)
            assertEquals(Category.PRIMARY, vm.uiState.value.threadCategory)
        }

    @Test
    fun resetDeliveryCadenceDeletesAccountScopedRuleBeforeGlobalRule() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = "902",
                        accountId = "acc-1",
                        threadId = "300",
                        subject = "CI build alert",
                        from = listOf(Address("CI", "alerts@ci.example")),
                        receivedAt = 1_765_850_200_000.0,
                        streamKey = "sender:alerts@ci.example|updates|auto",
                    ),
                mailboxId = "1",
                category = Category.UPDATES,
            )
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

            val vm = ThreadViewModel(repo, settings, threadId = "300", mailboxId = "1")
            advanceUntilIdle()

            val latestEmail = vm.uiState.value.latestEmail!!
            val streamScope = vm.scopeValueFor(StreamScopeKind.STREAM)!!

            val globalRule =
                repo.setStreamRule(
                    accountId = null,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "  ${streamScope.uppercase()}  ",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                )
            val accountRule =
                repo.setStreamRule(
                    accountId = latestEmail.accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamScope,
                    deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                )

            // First reset deletes the account-scoped rule while preserving the global rule.
            vm.resetDeliveryCadence(StreamScopeKind.STREAM)
            advanceUntilIdle()
            assertEquals(listOf(globalRule.id), repo.streamRules.value.map { it.id })

            // Second reset falls back to deleting the global rule.
            vm.resetDeliveryCadence(StreamScopeKind.STREAM)
            advanceUntilIdle()
            assertTrue(repo.streamRules.value.isEmpty())
            assertFalse(repo.streamRules.value.any { it.id == accountRule.id || it.id == globalRule.id })
        }

    @Test
    fun saveDeliveryCadenceScheduledDigestAutoEnablesDigestAndEmitsFormattedTimeFeedback() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            settings.setNotificationDigestTime(9, 30)
            settings.setNotificationsEnabled(false)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            assertFalse(settings.settings.value.notificationDigestEnabled)
            assertFalse(settings.settings.value.notificationsEnabled)

            vm.events.test {
                vm.saveDeliveryCadence(StreamScopeKind.SENDER, DeliveryMode.SCHEDULED_DIGEST)
                advanceUntilIdle()

                assertTrue(settings.settings.value.notificationDigestEnabled)
                assertFalse(settings.settings.value.notificationsEnabled)
                assertEquals(
                    ThreadEvent.ShowMessageRes(R.string.cadence_digest_auto_enabled, formatArg = "09:30"),
                    awaitItem(),
                )

                // Subsequent save when digest is already enabled still reports the active digest time.
                vm.saveDeliveryCadence(StreamScopeKind.DOMAIN, DeliveryMode.SCHEDULED_DIGEST)
                advanceUntilIdle()
                assertEquals(
                    ThreadEvent.ShowMessageRes(R.string.cadence_digest_saved_at_time, formatArg = "09:30"),
                    awaitItem(),
                )

                // Non-digest modes keep standard saved feedback.
                vm.saveDeliveryCadence(StreamScopeKind.SENDER, DeliveryMode.SILENT_IN_INBOX)
                advanceUntilIdle()
                assertEquals(
                    ThreadEvent.ShowMessageRes(R.string.thread_cadence_saved),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun createMailboxAndMoveThreadEmitsActionCompletedMove() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            vm.events.test {
                val result =
                    vm.createMailboxAndMoveThread(
                        accountId = "acc-1",
                        name = "Receipts",
                    )
                assertTrue(result.isSuccess)
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MOVE), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun alwaysAllowRemoteImagesFromSenderPersistsNormalizedEmailAndIgnoresInvalid() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            vm.alwaysAllowRemoteImagesFromSender("")
            vm.alwaysAllowRemoteImagesFromSender("   ")
            vm.alwaysAllowRemoteImagesFromSender("not-a-valid-email")
            advanceUntilIdle()
            assertTrue(
                settings.settings.value.allowedRemoteImageSenders
                    .isEmpty(),
            )

            vm.alwaysAllowRemoteImagesFromSender("  Digest@GitHub.COM ")
            vm.alwaysAllowRemoteImagesFromSender("digest@github.com")
            advanceUntilIdle()
            assertEquals(setOf("digest@github.com"), settings.settings.value.allowedRemoteImageSenders)
        }

    @Test
    fun printThreadFetchesUnloadedCollapsedBodiesAndEmitsPrintDocument() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()
            // Mark older message "101" as read so it starts collapsed and unloaded.
            repo.setKeywords(listOf("101"), add = listOf(Keyword.SEEN))

            // Thread 201 has two messages: "101" (older, read/collapsed/unloaded) and "102" (latest, loaded)
            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            assertNull(vm.uiState.value.bodies["101"])
            assertNotNull(vm.uiState.value.bodies["102"])

            vm.events.test {
                vm.printThread()
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(vm.uiState.value.subject, event.jobTitle)
                assertEquals(2, event.messages.size)
                assertFalse(event.allowRemoteImages)
                assertNotNull(vm.uiState.value.bodies["101"])
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printMessageRespectsRemoteImagePermissionAndEmitsSingleMessage() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()
            vm.allowRemoteImages("101")

            vm.events.test {
                vm.printMessage("101")
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(1, event.messages.size)
                assertTrue(event.allowRemoteImages)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printMessageRespectsPersistedSenderRemoteImageAllowlist() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()
            val senderEmail =
                vm.uiState.value.emails
                    .first { it.id == "101" }
                    .from
                    .first()
                    .email
            vm.alwaysAllowRemoteImagesFromSender(senderEmail)
            advanceUntilIdle()

            vm.events.test {
                vm.printMessage("101")
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(1, event.messages.size)
                assertTrue(event.allowRemoteImages)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printThreadEmitsErrorSnackbarWhenBodyLoadFails() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val failingBodyGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId == "101") {
                            throw MailCoreException.Network("offline")
                        }
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = failingBodyGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            vm.events.test {
                vm.printThread()
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.ShowMessageRes
                assertEquals(R.string.error_network, event.resId)
                assertFalse(vm.uiState.value.isPreparingPrint)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printThreadSingleFlightIgnoresDuplicateTapsAndTracksPreparingState() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val bodyGate = CompletableDeferred<RenderedBody>()
            val fetchCount = AtomicInteger(0)
            val gatedGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId == "101") {
                            fetchCount.incrementAndGet()
                            return bodyGate.await()
                        }
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gatedGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)
            // Mark older message "101" as read so it starts collapsed and is only fetched on printThread().
            delegate.setKeywords(listOf("101"), add = listOf(Keyword.SEEN))

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isPreparingPrint)

            vm.events.test {
                vm.printThread()
                runCurrent()
                assertTrue(vm.uiState.value.isPreparingPrint)

                // Repeated taps while preparing must not trigger duplicate fetches or events.
                vm.printThread()
                vm.printMessage("102")
                runCurrent()
                assertEquals(1, fetchCount.get())

                bodyGate.complete(delegate.body("101"))
                advanceUntilIdle()

                val firstEvent = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(2, firstEvent.messages.size)
                // Remains preparing until UI signals print dialog started or failed.
                assertTrue(vm.uiState.value.isPreparingPrint)

                // Still guarded before onPrintFinished().
                vm.printMessage("102")
                advanceUntilIdle()
                expectNoEvents()

                vm.onPrintFinished()
                assertFalse(vm.uiState.value.isPreparingPrint)

                // Subsequent print request now succeeds.
                vm.printMessage("102")
                advanceUntilIdle()
                val secondEvent = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(1, secondEvent.messages.size)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printThreadFetchesUncachedBodiesConcurrentlyWithBoundedParallelism() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val syntheticEmails =
                (1..6).map { idx ->
                    EmailSummary(
                        id = "p-$idx",
                        accountId = "acc-1",
                        threadId = "t-parallel",
                        subject = "Parallel print thread",
                        from = listOf(Address(name = "Sender $idx", email = "sender$idx@example.com")),
                        to = listOf(Address(email = "me@example.com")),
                        cc = emptyList(),
                        receivedAt = 1_765_850_000_000.0 + idx * 1000.0,
                        preview = "Preview $idx",
                        isSeen = true,
                        isFlagged = false,
                        hasAttachment = false,
                        isDraft = false,
                    )
                }
            val inFlight = AtomicInteger(0)
            val maxObservedConcurrency = AtomicInteger(0)
            val parallelGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> =
                        if (threadId == "t-parallel") {
                            syntheticEmails
                        } else {
                            delegate.threadEmails(threadId, contextMailboxId)
                        }

                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId.startsWith("p-")) {
                            val current = inFlight.incrementAndGet()
                            maxObservedConcurrency.accumulateAndGet(current, ::maxOf)
                            try {
                                delay(100)
                                return RenderedBody(
                                    html = "<p>Body $emailId</p>",
                                    text = "Body $emailId",
                                )
                            } finally {
                                inFlight.decrementAndGet()
                            }
                        }
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = parallelGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "t-parallel",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            // Latest message (p-6) was preloaded; reset max counter before printThread() fetches p-1..p-5.
            maxObservedConcurrency.set(0)

            vm.events.test {
                vm.printThread()
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(6, event.messages.size)
                assertEquals(
                    (1..6).map { "Body p-$it" },
                    event.messages.map { it.textBody },
                )
                assertTrue(
                    "Expected parallel body loading, max concurrency was ${maxObservedConcurrency.get()}",
                    maxObservedConcurrency.get() > 1,
                )
                assertTrue(
                    "Expected bounded parallelism <= ${ThreadViewModel.PRINT_BODY_LOAD_PARALLELISM}, was ${maxObservedConcurrency.get()}",
                    maxObservedConcurrency.get() <= ThreadViewModel.PRINT_BODY_LOAD_PARALLELISM,
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun printThreadCarriesAttachmentsAndMixedPerMessageRemoteImagePolicy() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val attachment =
                Attachment(
                    index = 0,
                    filename = "invoice.pdf",
                    mimeType = "application/pdf",
                    size = 4096.0,
                )
            val attachmentGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun body(emailId: String): RenderedBody {
                        val base = delegate.body(emailId)
                        return if (emailId == "101") {
                            base.copy(attachments = listOf(attachment))
                        } else {
                            base
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = attachmentGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()

            // Allow remote images only on message "101", keeping "102" blocked.
            vm.allowRemoteImages("101")

            vm.events.test {
                vm.printThread()
                advanceUntilIdle()

                val event = awaitItem() as ThreadEvent.PrintDocument
                assertEquals(2, event.messages.size)
                assertTrue(event.allowRemoteImages)
                assertTrue(event.messages[0].allowRemoteImages)
                assertEquals(listOf(attachment), event.messages[0].attachments)
                assertFalse(event.messages[1].allowRemoteImages)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun exportSourceSetsBusyStateBlocksConcurrentTapsAndClearsFlagOnSuccessAndFailure() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val saveGate = CompletableDeferred<String>()
            val saveCount = AtomicInteger(0)
            var shouldThrow = false
            val gatedGateway =
                object : MailCoreGateway by delegate {
                    override suspend fun saveSource(
                        emailId: String,
                        directory: String,
                    ): String {
                        val callIndex = saveCount.incrementAndGet()
                        if (callIndex == 1) {
                            return saveGate.await()
                        }
                        if (shouldThrow) {
                            throw MailCoreException.Storage("disk full")
                        }
                        return delegate.saveSource(emailId, directory)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gatedGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isExportingSource)

            val exportDir =
                kotlin.io.path
                    .createTempDirectory("puremail-export-busy-test")
                    .toFile()
            try {
                vm.events.test {
                    vm.exportSource(exportDir.absolutePath, emailId = "101")
                    runCurrent()
                    assertTrue(vm.uiState.value.isExportingSource)

                    // Concurrent taps while exporting must be ignored.
                    vm.exportSource(exportDir.absolutePath, emailId = "101")
                    vm.exportSource(exportDir.absolutePath, emailId = "102")
                    runCurrent()
                    assertEquals(1, saveCount.get())

                    saveGate.complete("${exportDir.absolutePath}/message-101.eml")
                    advanceUntilIdle()

                    assertEquals(
                        ThreadEvent.ShareSourceFile("${exportDir.absolutePath}/message-101.eml"),
                        awaitItem(),
                    )
                    assertFalse(vm.uiState.value.isExportingSource)

                    // Failure path also clears isExportingSource in finally.
                    shouldThrow = true
                    vm.exportSource(exportDir.absolutePath, emailId = "102")
                    advanceUntilIdle()

                    val errEvent = awaitItem() as ThreadEvent.ShowMessageRes
                    assertEquals(R.string.error_storage, errEvent.resId)
                    assertFalse(vm.uiState.value.isExportingSource)
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                exportDir.deleteRecursively()
            }
        }

    @Test
    fun `delete in Trash opens confirmation dialog and only expunges after confirmation`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val trash = repo.mailboxes.value.first { it.accountId == inbox.accountId && it.role == MailboxRole.TRASH }
            val movedThread = gateway.listThreads(ThreadScope.Mailbox(inbox.id)).threads.first()
            gateway.moveThread(inbox.id, movedThread.threadId, Destination.Trash, 0)

            val vm = ThreadViewModel(repo, settings, threadId = movedThread.threadId, mailboxId = trash.id)
            advanceUntilIdle()

            assertTrue(vm.willDeletePermanently())
            vm.events.test {
                vm.delete(undoMessage = "Moved to Trash", permanentDeletedMessage = "Deleted forever")
                advanceUntilIdle()

                assertEquals(
                    top.xihale.puremail.data.PermanentDeleteReason.TRASH_OR_JUNK,
                    vm.uiState.value.pendingPermanentDeleteReason,
                )
                assertTrue(gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads.any { it.threadId == movedThread.threadId })
                expectNoEvents()

                vm.dismissPermanentDeleteDialog()
                assertNull(vm.uiState.value.pendingPermanentDeleteReason)
                assertTrue(gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads.any { it.threadId == movedThread.threadId })

                vm.delete(undoMessage = "Moved to Trash", permanentDeletedMessage = "Deleted forever")
                vm.confirmPermanentDelete()
                advanceUntilIdle()

                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.DELETE), awaitItem())
                assertNull(vm.uiState.value.pendingPermanentDeleteReason)
                assertTrue(gateway.listThreads(ThreadScope.Mailbox(trash.id)).threads.none { it.threadId == movedThread.threadId })
                assertEquals("Deleted forever", undo.activeEntry.value?.message)
                assertNull(undo.activeEntry.value?.actionLabel)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `delete in Trash-less account prompts with NO_TRASH_MAILBOX while Inbox with Trash deletes directly`() =
        runTest {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val trashlessGateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun listMailboxes(accountId: String?): List<Mailbox> = baseGateway.listMailboxes(accountId).filterNot { it.role == MailboxRole.TRASH }
                }
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val repo =
                MailRepository(
                    gateway = trashlessGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val inbox = repo.mailboxes.value.first { it.role == MailboxRole.INBOX }
            val targetThread = trashlessGateway.listThreads(ThreadScope.Mailbox(inbox.id)).threads.first()

            val vm = ThreadViewModel(repo, settings, threadId = targetThread.threadId, mailboxId = inbox.id)
            advanceUntilIdle()

            assertTrue(vm.willDeletePermanently())
            vm.delete(permanentDeletedMessage = "Deleted forever")
            advanceUntilIdle()
            assertEquals(
                top.xihale.puremail.data.PermanentDeleteReason.NO_TRASH_MAILBOX,
                vm.uiState.value.pendingPermanentDeleteReason,
            )

            // Normal Inbox with Trash folder deletes directly without dialog.
            val normalRepo =
                MailRepository(
                    gateway = baseGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                )
            normalRepo.boot(prefetchUi = false)
            val normalVm = ThreadViewModel(normalRepo, settings, threadId = targetThread.threadId, mailboxId = inbox.id)
            advanceUntilIdle()
            assertFalse(normalVm.willDeletePermanently())
            normalVm.events.test {
                normalVm.delete(undoMessage = "Moved to Trash")
                advanceUntilIdle()
                assertNull(normalVm.uiState.value.pendingPermanentDeleteReason)
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.DELETE), awaitItem())
                assertEquals("Moved to Trash", undo.activeEntry.value?.message)
                assertEquals("Undo", undo.activeEntry.value?.actionLabel)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun loadThreadExpandsUnreadPlusLatestFoldsMiddleReadRunAndTargetsFirstUnread() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            // 7 messages: 0..4 read, 5..6 unread
            val syntheticEmails =
                (0..6).map { idx ->
                    EmailSummary(
                        id = "m-$idx",
                        accountId = "acc-1",
                        threadId = "t-long-unread",
                        subject = "Q4 Release Readiness",
                        from = listOf(Address(name = "Sender $idx", email = "sender$idx@example.com")),
                        to = listOf(Address(email = "me@example.com")),
                        receivedAt = 1_765_850_000_000.0 + idx * 1000.0,
                        preview = "Message $idx",
                        isSeen = idx < 5,
                    )
                }
            val seenMarkedIds = mutableListOf<String>()
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = if (threadId == "t-long-unread") syntheticEmails else delegate.threadEmails(threadId, contextMailboxId)

                    override suspend fun body(emailId: String): RenderedBody =
                        if (emailId.startsWith("m-")) {
                            RenderedBody(html = "<p>Body $emailId</p>", text = "Body $emailId")
                        } else {
                            delegate.body(emailId)
                        }

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        if (Keyword.SEEN in add) seenMarkedIds.addAll(emailIds)
                        delegate.setKeywords(emailIds, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "t-long-unread", mailboxId = "1")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(setOf("m-5", "m-6"), state.expandedEmailIds)
            assertEquals("m-5", state.initialScrollTargetEmailId)
            assertEquals(listOf("m-5", "m-6"), seenMarkedIds)

            // Display items: m-0, folded(m-1..m-4), m-5, m-6
            val displayItems = state.displayItems
            assertEquals(4, displayItems.size)
            assertEquals("m-0", (displayItems[0] as ThreadDisplayItem.Message).email.id)
            val folded = displayItems[1] as ThreadDisplayItem.FoldedMessages
            assertEquals(listOf("m-1", "m-2", "m-3", "m-4"), folded.emails.map { it.id })
            assertEquals("m-5", (displayItems[2] as ThreadDisplayItem.Message).email.id)
            assertEquals("m-6", (displayItems[3] as ThreadDisplayItem.Message).email.id)

            // Tapping the folded strip reveals hidden messages without changing read or expanded state.
            seenMarkedIds.clear()
            vm.unfoldMiddleMessages()
            val unfoldedState = vm.uiState.value
            assertEquals(7, unfoldedState.displayItems.size)
            assertTrue(unfoldedState.displayItems.all { it is ThreadDisplayItem.Message })
            assertEquals(setOf("m-5", "m-6"), unfoldedState.expandedEmailIds)
            assertTrue(seenMarkedIds.isEmpty())
        }

    @Test
    fun loadThreadCapsAutoExpandedUnreadMarksOnlyExpandedSeenAndToggleExpandMarksRead() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            // 8 unread messages: exceeds MAX_AUTO_EXPANDED_UNREAD (5)
            val syntheticEmails =
                (1..8).map { idx ->
                    EmailSummary(
                        id = "u-$idx",
                        accountId = "acc-1",
                        threadId = "t-many-unread",
                        subject = "Active incident",
                        from = listOf(Address(name = "Sender $idx", email = "sender$idx@example.com")),
                        to = listOf(Address(email = "me@example.com")),
                        receivedAt = 1_765_850_000_000.0 + idx * 1000.0,
                        preview = "Unread $idx",
                        isSeen = false,
                    )
                }
            val seenMarkedBatches = mutableListOf<List<String>>()
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = if (threadId == "t-many-unread") syntheticEmails else delegate.threadEmails(threadId, contextMailboxId)

                    override suspend fun body(emailId: String): RenderedBody =
                        if (emailId.startsWith("u-")) {
                            RenderedBody(html = "<p>Body $emailId</p>", text = "Body $emailId")
                        } else {
                            delegate.body(emailId)
                        }

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        if (Keyword.SEEN in add) seenMarkedBatches.add(emailIds)
                        delegate.setKeywords(emailIds, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            val vm = ThreadViewModel(repo, settings, threadId = "t-many-unread", mailboxId = "1")
            advanceUntilIdle()

            val state = vm.uiState.value
            // Auto-expanded unread count is capped at 5 (first 4 unread + latest u-8).
            assertEquals(ThreadViewModel.MAX_AUTO_EXPANDED_UNREAD, state.expandedEmailIds.size)
            assertEquals(setOf("u-1", "u-2", "u-3", "u-4", "u-8"), state.expandedEmailIds)
            assertEquals("u-1", state.initialScrollTargetEmailId)

            // Only expanded emails were marked SEEN; collapsed unread emails u-5, u-6, u-7 remain unread.
            assertEquals(listOf(listOf("u-1", "u-2", "u-3", "u-4", "u-8")), seenMarkedBatches)
            val emailsById = state.emails.associateBy { it.id }
            assertTrue(emailsById.getValue("u-1").isSeen)
            assertTrue(emailsById.getValue("u-8").isSeen)
            assertFalse(emailsById.getValue("u-5").isSeen)
            assertFalse(emailsById.getValue("u-6").isSeen)
            assertFalse(emailsById.getValue("u-7").isSeen)
            assertNull(state.bodies["u-5"])

            // Expanding a collapsed unread email marks it as read and loads its body.
            vm.toggleExpand("u-5")
            advanceUntilIdle()

            val afterExpand = vm.uiState.value
            assertTrue("u-5" in afterExpand.expandedEmailIds)
            assertTrue(afterExpand.emails.first { it.id == "u-5" }.isSeen)
            assertNotNull(afterExpand.bodies["u-5"])
            assertEquals(listOf("u-5"), seenMarkedBatches.last())
            // u-6 and u-7 remain unread.
            assertFalse(afterExpand.emails.first { it.id == "u-6" }.isSeen)
            assertFalse(afterExpand.emails.first { it.id == "u-7" }.isSeen)
        }

    @Test
    fun allReadThreadTargetsLatestFoldsThreeOrMoreAndSkipsFoldUnderThreshold() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)

            fun makeReadEmails(
                threadId: String,
                count: Int,
            ) = (1..count).map { idx ->
                EmailSummary(
                    id = "$threadId-$idx",
                    accountId = "acc-1",
                    threadId = threadId,
                    subject = "All read $threadId",
                    from = listOf(Address(name = "Sender $idx", email = "sender$idx@example.com")),
                    to = listOf(Address(email = "me@example.com")),
                    receivedAt = 1_765_850_000_000.0 + idx * 1000.0,
                    preview = "Read $idx",
                    isSeen = true,
                )
            }
            val threads =
                mapOf(
                    "t-single" to makeReadEmails("t-single", 1),
                    "t-four" to makeReadEmails("t-four", 4),
                    "t-five" to makeReadEmails("t-five", 5),
                )
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = threads[threadId] ?: delegate.threadEmails(threadId, contextMailboxId)

                    override suspend fun body(emailId: String): RenderedBody =
                        if (emailId.startsWith("t-")) {
                            RenderedBody(html = "<p>Body $emailId</p>", text = "Body $emailId")
                        } else {
                            delegate.body(emailId)
                        }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                )
            repo.boot(prefetchUi = false)

            // Single-message thread: no auto-scroll target, no folding, not all-expanded toggleable.
            val singleVm = ThreadViewModel(repo, settings, threadId = "t-single", mailboxId = "1")
            advanceUntilIdle()
            assertNull(singleVm.uiState.value.initialScrollTargetEmailId)
            assertEquals(1, singleVm.uiState.value.displayItems.size)
            assertFalse(singleVm.uiState.value.areAllEmailsExpanded)

            // 4-message all-read thread: only 2 middle messages (< 3), so no folding; targets latest.
            val fourVm = ThreadViewModel(repo, settings, threadId = "t-four", mailboxId = "1")
            advanceUntilIdle()
            assertEquals("t-four-4", fourVm.uiState.value.initialScrollTargetEmailId)
            assertEquals(4, fourVm.uiState.value.displayItems.size)
            assertTrue(
                fourVm.uiState.value.displayItems
                    .all { it is ThreadDisplayItem.Message },
            )

            // 5-message all-read thread: 3 middle messages (>= 3), folded into 1 strip; targets latest.
            val fiveVm = ThreadViewModel(repo, settings, threadId = "t-five", mailboxId = "1")
            advanceUntilIdle()
            assertEquals("t-five-5", fiveVm.uiState.value.initialScrollTargetEmailId)
            assertEquals(3, fiveVm.uiState.value.displayItems.size)
            val folded = fiveVm.uiState.value.displayItems[1] as ThreadDisplayItem.FoldedMessages
            assertEquals(3, folded.count)
        }

    @Test
    fun expandAllUnfoldsLoadsBodiesWithBoundedParallelismAndCollapseAllResetsToLatest() =
        runTest {
            val delegate = FakeMailCoreGateway(seedSampleData = true)
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val syntheticEmails =
                (1..7).map { idx ->
                    EmailSummary(
                        id = "ea-$idx",
                        accountId = "acc-1",
                        threadId = "t-expand-all",
                        subject = "Expand all thread",
                        from = listOf(Address(name = "Sender $idx", email = "sender$idx@example.com")),
                        to = listOf(Address(email = "me@example.com")),
                        receivedAt = 1_765_850_000_000.0 + idx * 1000.0,
                        preview = "Preview $idx",
                        isSeen = true,
                    )
                }
            val inFlight = AtomicInteger(0)
            val maxObservedConcurrency = AtomicInteger(0)
            val gateway =
                object : MailCoreGateway by delegate {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = if (threadId == "t-expand-all") syntheticEmails else delegate.threadEmails(threadId, contextMailboxId)

                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId.startsWith("ea-")) {
                            val current = inFlight.incrementAndGet()
                            maxObservedConcurrency.accumulateAndGet(current, ::maxOf)
                            try {
                                delay(100)
                                return RenderedBody(html = "<p>Body $emailId</p>", text = "Body $emailId")
                            } finally {
                                inFlight.decrementAndGet()
                            }
                        }
                        return delegate.body(emailId)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "t-expand-all",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            // Initial state: latest expanded, 5 middle messages folded.
            assertEquals(setOf("ea-7"), vm.uiState.value.expandedEmailIds)
            assertFalse(vm.uiState.value.areAllEmailsExpanded)
            assertEquals(3, vm.uiState.value.displayItems.size)
            maxObservedConcurrency.set(0)

            // Expand all unfolds middle strip and loads remaining 6 bodies with bounded concurrency.
            vm.expandAll()
            advanceUntilIdle()

            val expandedState = vm.uiState.value
            assertTrue(expandedState.areAllEmailsExpanded)
            assertEquals((1..7).map { "ea-$it" }.toSet(), expandedState.expandedEmailIds)
            assertEquals(7, expandedState.displayItems.size)
            assertTrue(expandedState.displayItems.all { it is ThreadDisplayItem.Message })
            assertEquals(7, expandedState.bodies.size)
            assertTrue(
                "Expected parallel body loading, max concurrency was ${maxObservedConcurrency.get()}",
                maxObservedConcurrency.get() > 1,
            )
            assertTrue(
                "Expected bounded parallelism <= ${ThreadViewModel.PRINT_BODY_LOAD_PARALLELISM}, was ${maxObservedConcurrency.get()}",
                maxObservedConcurrency.get() <= ThreadViewModel.PRINT_BODY_LOAD_PARALLELISM,
            )

            // Collapse all collapses back to latest only and restores middle folding.
            vm.collapseAll()
            val collapsedState = vm.uiState.value
            assertFalse(collapsedState.areAllEmailsExpanded)
            assertEquals(setOf("ea-7"), collapsedState.expandedEmailIds)
            assertEquals(3, collapsedState.displayItems.size)
            assertTrue(collapsedState.displayItems[1] is ThreadDisplayItem.FoldedMessages)
        }

    @Test
    fun muteThreadArchivesAndRegistersUndoAndUnmuteOffersMoveToInboxWhenArchived() =
        runTest {
            val (settings, repo) = createRepo(backgroundScope)
            repo.boot()

            val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isMuted)

            vm.events.test {
                vm.mute("Conversation muted")
                advanceUntilIdle()

                val completed = awaitItem()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MUTE), completed)
                assertTrue(vm.uiState.value.isMuted)
                assertTrue(repo.threadIsMuted("201"))
                assertEquals(
                    "Conversation muted",
                    repo.undoManager.activeEntry.value
                        ?.message,
                )

                // Undo clears mute and restores to Inbox
                repo.undoManager.undo()
                advanceUntilIdle()
                assertFalse(repo.threadIsMuted("201"))

                // Mute again, then unmute from Archive mailbox -> offers Move to Inbox snackbar
                vm.mute("Conversation muted")
                advanceUntilIdle()
                awaitItem()
                assertTrue(repo.threadIsMuted("201"))

                val accountId =
                    repo.mailboxes.value
                        .first { it.id == "1" }
                        .accountId
                val archiveId =
                    repo.mailboxes.value
                        .first { it.accountId == accountId && it.role == MailboxRole.ARCHIVE }
                        .id
                val archivedVm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = archiveId)
                advanceUntilIdle()
                assertTrue(archivedVm.uiState.value.isMuted)

                archivedVm.events.test {
                    archivedVm.unmute(
                        unmutedMessage = "Conversation unmuted",
                        moveToInboxLabel = "Move to Inbox",
                        movedToInboxMessage = "Moved to Inbox",
                    )
                    advanceUntilIdle()

                    val unmuteEvent = awaitItem()
                    assertEquals(
                        ThreadEvent.ShowUnmutedMoveToInbox(
                            message = "Conversation unmuted",
                            actionLabel = "Move to Inbox",
                            movedMessage = "Moved to Inbox",
                        ),
                        unmuteEvent,
                    )
                    assertFalse(archivedVm.uiState.value.isMuted)
                    assertFalse(repo.threadIsMuted("201"))
                    cancelAndIgnoreRemainingEvents()
                }
                cancelAndIgnoreRemainingEvents()
            }
        }

    fun saveAllAttachmentsExtractsExportsCleansUpAndEmitsSuccessSnackbar() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "report.pdf", mimeType = "application/pdf", size = 2048.0),
                    Attachment(index = 1, filename = "chart.png", mimeType = "image/png", size = 4096.0),
                    Attachment(index = 2, filename = "notes.txt", mimeType = "text/plain", size = 512.0),
                )
            val createdTempFiles = mutableListOf<File>()
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val email =
                EmailSummary(
                    id = "att-email-1",
                    accountId = "acc-1",
                    threadId = "thread-att-1",
                    from = listOf(Address("Sender", "sender@example.com")),
                    to = listOf(Address("Me", "me@example.com")),
                    subject = "Quarterly files",
                    preview = "See attached",
                    receivedAt = 1_700_000_000_000.0,
                    hasAttachment = true,
                    isSeen = true,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = listOf(email)

                    override suspend fun body(emailId: String): RenderedBody =
                        RenderedBody(
                            text = "Body",
                            html = null,
                            hasRemoteContent = false,
                            attachments = attachments,
                        )

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            val att = attachments.first { it.index == idx }
                            val file = File(dir, att.filename).apply { writeText("content-$idx") }
                            createdTempFiles += file
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val cacheDir = Files.createTempDirectory("puremail-save-all-cache").toFile()
            val emlTempDir = Files.createTempDirectory("puremail-save-all-eml").toFile()
            val touchedPaths = mutableListOf<String>()
            val exportedNames = mutableListOf<String>()
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempDir },
                    touchAttachmentFile = { path -> touchedPaths += path },
                    defaultExportToDownloads = { sourcePath, filename, _ ->
                        assertTrue("Expected cached file to exist during export", File(sourcePath).exists())
                        exportedNames += filename
                        Result.success(filename)
                    },
                    ioDispatcher = testDispatcher,
                )
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-att-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    bulkAttachmentExporter = exporter,
                )
            advanceUntilIdle()

            try {
                vm.bulkAttachmentEvents.test {
                    vm.saveAllAttachments(emailId = email.id)
                    advanceUntilIdle()

                    val event = awaitItem()
                    assertEquals(BulkAttachmentExportKey.Email(email.id), event.key)
                    assertEquals(3, event.savedCount)
                    assertEquals(3, event.totalCount)
                    assertTrue(event.failures.isEmpty())
                    cancelAndIgnoreRemainingEvents()
                }

                assertEquals(listOf("report.pdf", "chart.png", "notes.txt"), exportedNames)
                assertTrue(
                    vm.uiState.value.savingAllAttachmentsEmailIds
                        .isEmpty(),
                )
                assertEquals(3, createdTempFiles.size)
                assertEquals(3, touchedPaths.size)
                assertTrue(
                    "Expected cached files to remain in attachmentsCacheDir after export",
                    createdTempFiles.all { it.exists() },
                )
            } finally {
                cacheDir.deleteRecursively()
                emlTempDir.deleteRecursively()
            }
        }

    @Test
    fun saveAllAttachmentsGuardsAgainstDuplicateConcurrentTapsPerMessage() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 200.0),
                )
            val gate = CompletableDeferred<Unit>()
            val saveCalls = AtomicInteger(0)
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val email =
                EmailSummary(
                    id = "att-email-dup",
                    accountId = "acc-1",
                    threadId = "thread-att-dup",
                    from = listOf(Address("Sender", "sender@example.com")),
                    to = listOf(Address("Me", "me@example.com")),
                    subject = "Duplicate guard",
                    preview = "Preview",
                    receivedAt = 1_700_000_000_000.0,
                    hasAttachment = true,
                    isSeen = true,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = listOf(email)

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body", html = null, hasRemoteContent = false, attachments = attachments)

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        saveCalls.incrementAndGet()
                        gate.await()
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            val file = File(dir, "file-$idx.pdf").apply { writeText("data") }
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val cacheDir = Files.createTempDirectory("puremail-save-all-dup").toFile()
            val emlTempDir = Files.createTempDirectory("puremail-save-all-dup-eml").toFile()
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempDir },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ -> Result.success(filename) },
                    ioDispatcher = testDispatcher,
                )
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-att-dup",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    bulkAttachmentExporter = exporter,
                )
            advanceUntilIdle()

            try {
                vm.saveAllAttachments(emailId = email.id)
                runCurrent()
                assertTrue(email.id in vm.uiState.value.savingAllAttachmentsEmailIds)

                // Second tap while active must be ignored.
                vm.saveAllAttachments(emailId = email.id)
                runCurrent()
                assertEquals(1, saveCalls.get())

                gate.complete(Unit)
                runCurrent()

                assertEquals(1, saveCalls.get())
                assertFalse(email.id in vm.uiState.value.savingAllAttachmentsEmailIds)
            } finally {
                cacheDir.deleteRecursively()
                emlTempDir.deleteRecursively()
            }
        }

    @Test
    fun saveAllAttachmentsHandlesPartialFailuresAndRetriesOnlyFailedIndices() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "ok.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "extract-fail.pdf", mimeType = "application/pdf", size = 200.0),
                    Attachment(index = 2, filename = "export-fail.pdf", mimeType = "application/pdf", size = 300.0),
                )
            val createdCacheFiles = mutableListOf<File>()
            val requestedBatches = mutableListOf<List<Int>>()
            var failExtract = true
            var failExport = true
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val email =
                EmailSummary(
                    id = "att-email-partial",
                    accountId = "acc-1",
                    threadId = "thread-att-partial",
                    from = listOf(Address("Sender", "sender@example.com")),
                    to = listOf(Address("Me", "me@example.com")),
                    subject = "Partial failure",
                    preview = "Preview",
                    receivedAt = 1_700_000_000_000.0,
                    hasAttachment = true,
                    isSeen = true,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = listOf(email)

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body", html = null, hasRemoteContent = false, attachments = attachments)

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        requestedBatches += indices
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            if (idx == 1 && failExtract) {
                                SavedAttachmentResult(index = idx, error = "not found")
                            } else {
                                val file = File(dir, "file-$idx.pdf").apply { writeText("payload-$idx") }
                                createdCacheFiles += file
                                SavedAttachmentResult(index = idx, path = file.absolutePath)
                            }
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val cacheDir = Files.createTempDirectory("puremail-save-all-partial").toFile()
            val emlTempDir = Files.createTempDirectory("puremail-save-all-partial-eml").toFile()
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempDir },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ ->
                        if (filename == "export-fail.pdf" && failExport) {
                            Result.failure(IOException("disk full"))
                        } else {
                            Result.success(filename)
                        }
                    },
                    ioDispatcher = testDispatcher,
                )
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-att-partial",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    bulkAttachmentExporter = exporter,
                )
            advanceUntilIdle()

            try {
                vm.bulkAttachmentEvents.test {
                    vm.saveAllAttachments(emailId = email.id)
                    advanceUntilIdle()

                    val partialEvent = awaitItem()
                    assertEquals(1, partialEvent.savedCount)
                    assertEquals(2, partialEvent.failedCount)
                    assertEquals("extract-fail.pdf", partialEvent.failures[0].filename)
                    assertEquals(R.string.error_not_found, partialEvent.failures[0].error.messageRes)
                    assertEquals("export-fail.pdf", partialEvent.failures[1].filename)
                    assertEquals(R.string.error_io, partialEvent.failures[1].error.messageRes)

                    failExtract = false
                    failExport = false
                    vm.retrySaveAllAttachments(email.id)
                    advanceUntilIdle()

                    val retryEvent = awaitItem()
                    assertEquals(2, retryEvent.savedCount)
                    assertTrue(retryEvent.failures.isEmpty())
                    cancelAndIgnoreRemainingEvents()
                }

                assertEquals(listOf(listOf(0, 1, 2), listOf(1, 2)), requestedBatches)
                assertTrue(
                    vm.uiState.value.savingAllAttachmentsEmailIds
                        .isEmpty(),
                )
                assertTrue(createdCacheFiles.all { it.exists() })
            } finally {
                cacheDir.deleteRecursively()
                emlTempDir.deleteRecursively()
            }
        }

    @Test
    fun saveAllAttachmentsEmitsErrorWhenRepositoryThrowsAndResetsState() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 200.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val email =
                EmailSummary(
                    id = "att-email-err",
                    accountId = "acc-1",
                    threadId = "thread-att-err",
                    from = listOf(Address("Sender", "sender@example.com")),
                    to = listOf(Address("Me", "me@example.com")),
                    subject = "Error case",
                    preview = "Preview",
                    receivedAt = 1_700_000_000_000.0,
                    hasAttachment = true,
                    isSeen = true,
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = listOf(email)

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body", html = null, hasRemoteContent = false, attachments = attachments)

                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> = throw IOException("storage error")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val cacheDir = Files.createTempDirectory("puremail-save-all-err").toFile()
            val emlTempDir = Files.createTempDirectory("puremail-save-all-err-eml").toFile()
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempDir },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ -> Result.success(filename) },
                    ioDispatcher = testDispatcher,
                )
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-att-err",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    bulkAttachmentExporter = exporter,
                )
            advanceUntilIdle()

            try {
                vm.bulkAttachmentEvents.test {
                    vm.saveAllAttachments(emailId = email.id)
                    advanceUntilIdle()

                    val event = awaitItem()
                    assertEquals(0, event.savedCount)
                    assertEquals(2, event.failedCount)
                    assertEquals("a.pdf", event.firstFailure?.filename)
                    assertEquals(R.string.error_io, event.firstFailure?.error?.messageRes)
                    cancelAndIgnoreRemainingEvents()
                }

                assertTrue(
                    vm.uiState.value.savingAllAttachmentsEmailIds
                        .isEmpty(),
                )
            } finally {
                cacheDir.deleteRecursively()
                emlTempDir.deleteRecursively()
            }
        }

    @Test
    fun threadFindIndexesFoldedAndCollapsedMessagesWithoutMarkingReadOrExpanding() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val emails =
                listOf(
                    EmailSummary(
                        id = "find-1",
                        accountId = "acc-1",
                        threadId = "thread-find-1",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Quarterly budget",
                        preview = "Initial budget",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "find-2",
                        accountId = "acc-1",
                        threadId = "thread-find-1",
                        from = listOf(Address("Bob", "bob@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Quarterly budget",
                        preview = "Middle 1",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "find-3",
                        accountId = "acc-1",
                        threadId = "thread-find-1",
                        from = listOf(Address("Carol", "carol@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Quarterly budget",
                        preview = "Middle 2",
                        receivedAt = 1_700_000_003_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "find-4",
                        accountId = "acc-1",
                        threadId = "thread-find-1",
                        from = listOf(Address("Eve", "eve@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Quarterly budget",
                        preview = "Middle 3",
                        receivedAt = 1_700_000_004_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "find-5",
                        accountId = "acc-1",
                        threadId = "thread-find-1",
                        from = listOf(Address("Dave", "dave@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Quarterly budget",
                        preview = "Latest",
                        receivedAt = 1_700_000_005_000.0,
                        isSeen = true,
                    ),
                )
            val bodiesById =
                mapOf(
                    "find-1" to RenderedBody(text = "No hits in message one.", html = null, hasRemoteContent = false),
                    "find-2" to RenderedBody(text = "", html = "<p>First invoice and second INVOICE inside folded cluster.</p>", hasRemoteContent = false),
                    "find-3" to RenderedBody(text = "Zero matches in folded message three.", html = null, hasRemoteContent = false),
                    "find-4" to RenderedBody(text = "Zero matches in folded message four.", html = null, hasRemoteContent = false),
                    "find-5" to RenderedBody(text = "Latest invoice summary.", html = null, hasRemoteContent = false),
                )
            val keywordUpdates = mutableListOf<String>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody = bodiesById[emailId] ?: error("Unknown email $emailId")

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        keywordUpdates.addAll(emailIds)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-find-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            // Initial state: middle read run (find-2, find-3, find-4) is folded; only latest (find-5) is expanded.
            assertEquals(setOf("find-5"), vm.uiState.value.expandedEmailIds)
            assertFalse(vm.uiState.value.isMiddleRunUnfolded)
            assertTrue(
                vm.uiState.value.displayItems
                    .any { it is ThreadDisplayItem.FoldedMessages },
            )

            // Activate find query -> loads missing bodies in background and indexes all messages.
            vm.updateFindQuery("invoice")
            advanceUntilIdle()

            val indexedState = vm.uiState.value
            assertEquals("invoice", indexedState.findQuery)
            assertEquals(mapOf("find-2" to 2, "find-5" to 1), indexedState.findMatchCounts)
            // Indexing must NOT auto-expand collapsed/folded cards or trigger read-state keyword writes.
            assertEquals(setOf("find-5"), indexedState.expandedEmailIds)
            assertFalse(indexedState.isMiddleRunUnfolded)
            assertTrue(keywordUpdates.isEmpty())

            // Navigating to match inside folded message find-2 unfolds cluster and expands ONLY find-2.
            vm.revealMessageForFind("find-2")
            advanceUntilIdle()

            val revealedState = vm.uiState.value
            assertTrue(revealedState.isMiddleRunUnfolded)
            assertEquals(setOf("find-5", "find-2"), revealedState.expandedEmailIds)
            assertFalse("find-1" in revealedState.expandedEmailIds)
            assertFalse("find-3" in revealedState.expandedEmailIds)
            assertFalse("find-4" in revealedState.expandedEmailIds)

            // Clearing query clears counts cleanly.
            vm.updateFindQuery("")
            advanceUntilIdle()
            assertEquals("", vm.uiState.value.findQuery)
            assertTrue(
                vm.uiState.value.findMatchCounts
                    .isEmpty(),
            )
        }

    @Test
    fun extractSearchableBodyTextAndCountBodyFindMatchesHandlesPlainAndHtmlBodies() {
        val plainBody = RenderedBody(text = "Order receipt #1 and RECEIPT #2", html = null, hasRemoteContent = false)
        assertEquals("Order receipt #1 and RECEIPT #2", extractSearchableBodyText(plainBody))
        assertEquals(2, countBodyFindMatches(plainBody, "receipt"))
        assertEquals(0, countBodyFindMatches(plainBody, "   "))

        val htmlOnlyBody =
            RenderedBody(
                text = "",
                html = "<html><head><style>.receipt { color: red; }</style></head><body><p>Your <b>Receipt</b> is ready.</p></body></html>",
                hasRemoteContent = false,
            )
        // Style tag text must not be counted; only visible body text matches.
        assertEquals(1, countBodyFindMatches(htmlOnlyBody, "receipt"))
    }

    @Test
    fun markUnreadFromMessageMarksSelectedAndNewerNonDraftMessagesWithUndo() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                listOf(
                    EmailSummary(
                        id = "m-1",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-1",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Roadmap",
                        preview = "Message 1",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "m-2",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-1",
                        from = listOf(Address("Bob", "bob@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Roadmap",
                        preview = "Message 2",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "m-3-draft",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-1",
                        from = listOf(Address("Me", "me@example.com")),
                        to = listOf(Address("Bob", "bob@example.com")),
                        subject = "Re: Roadmap",
                        preview = "Draft reply",
                        receivedAt = 1_700_000_003_000.0,
                        isSeen = true,
                        isDraft = true,
                    ),
                    EmailSummary(
                        id = "m-4",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-1",
                        from = listOf(Address("Carol", "carol@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Roadmap",
                        preview = "Message 4",
                        receivedAt = 1_700_000_004_000.0,
                        isSeen = true,
                    ),
                )
            val seenById = mutableMapOf("m-1" to true, "m-2" to true, "m-3-draft" to true, "m-4" to true)
            val keywordCalls = mutableListOf<Triple<List<String>, List<Keyword>, List<Keyword>>>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails.map { it.copy(isSeen = seenById[it.id] ?: it.isSeen) }

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body $emailId", html = null, hasRemoteContent = false)

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        keywordCalls += Triple(emailIds, add, remove)
                        if (Keyword.SEEN in remove) {
                            emailIds.forEach { seenById[it] = false }
                        }
                        if (Keyword.SEEN in add) {
                            emailIds.forEach { seenById[it] = true }
                        }
                    }
                }
            val settings = InMemorySettingsRepository()
            val undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L)
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = undoManager,
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-checkpoint-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            keywordCalls.clear()

            // Mid-thread selection marks m-2 and m-4 unread, keeping m-1 read and excluding draft m-3-draft.
            vm.events.test {
                vm.markUnreadFromMessage("m-2")
                runCurrent()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MARK_UNREAD), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertEquals(1, keywordCalls.size)
            assertEquals(Triple(listOf("m-2", "m-4"), emptyList<Keyword>(), listOf(Keyword.SEEN)), keywordCalls.single())
            assertEquals(true, seenById["m-1"])
            assertEquals(false, seenById["m-2"])
            assertEquals(true, seenById["m-3-draft"])
            assertEquals(false, seenById["m-4"])

            // Undo restores SEEN on m-2 and m-4.
            assertNotNull(undoManager.activeEntry.value)
            assertTrue(undoManager.undo())
            runCurrent()
            assertEquals(2, keywordCalls.size)
            assertEquals(Triple(listOf("m-2", "m-4"), listOf(Keyword.SEEN), emptyList<Keyword>()), keywordCalls.last())
            assertEquals(true, seenById["m-2"])
            assertEquals(true, seenById["m-4"])
        }

    @Test
    fun markUnreadFromMessageLatestMessageMarksOnlyLatestUnread() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                listOf(
                    EmailSummary(
                        id = "latest-1",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-2",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Status",
                        preview = "First",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "latest-2",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-2",
                        from = listOf(Address("Bob", "bob@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Status",
                        preview = "Second",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                    ),
                )
            val keywordCalls = mutableListOf<Triple<List<String>, List<Keyword>, List<Keyword>>>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body $emailId", html = null, hasRemoteContent = false)

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        keywordCalls += Triple(emailIds, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-checkpoint-2",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            keywordCalls.clear()

            vm.events.test {
                vm.markUnreadFromMessage("latest-2")
                advanceUntilIdle()
                assertEquals(ThreadEvent.ActionCompleted(ThreadTriageAction.MARK_UNREAD), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertEquals(
                listOf(Triple(listOf("latest-2"), emptyList<Keyword>(), listOf(Keyword.SEEN))),
                keywordCalls,
            )
        }

    @Test
    fun markUnreadFromMessageIgnoresUnknownIdAndTrailingDraftOnly() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                listOf(
                    EmailSummary(
                        id = "noop-1",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-3",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Notes",
                        preview = "First",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "noop-draft",
                        accountId = "acc-1",
                        threadId = "thread-checkpoint-3",
                        from = listOf(Address("Me", "me@example.com")),
                        to = listOf(Address("Alice", "alice@example.com")),
                        subject = "Re: Notes",
                        preview = "Trailing draft",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                        isDraft = true,
                    ),
                )
            val keywordCalls = mutableListOf<Triple<List<String>, List<Keyword>, List<Keyword>>>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody = RenderedBody(text = "Body $emailId", html = null, hasRemoteContent = false)

                    override suspend fun setKeywords(
                        emailIds: List<String>,
                        add: List<Keyword>,
                        remove: List<Keyword>,
                    ) {
                        keywordCalls += Triple(emailIds, add, remove)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope, defaultHoldMs = 5_000L),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-checkpoint-3",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            keywordCalls.clear()

            vm.events.test {
                vm.markUnreadFromMessage("missing-id")
                vm.markUnreadFromMessage("noop-draft")
                advanceUntilIdle()
                expectNoEvents()
            }

            assertTrue(keywordCalls.isEmpty())
        }

    private fun createTaggingDispatcher(
        delegate: CoroutineDispatcher,
        tag: String,
        activeTag: ThreadLocal<String>,
    ): CoroutineDispatcher =
        object : CoroutineDispatcher() {
            override fun dispatch(
                context: CoroutineContext,
                block: Runnable,
            ) {
                delegate.dispatch(context) {
                    val previous = activeTag.get()
                    activeTag.set(tag)
                    try {
                        block.run()
                    } finally {
                        activeTag.set(previous)
                    }
                }
            }
        }

    @Test
    fun loadBodySuspendWithActiveFindQueryStripsHtmlOnDefaultDispatcherNotMain() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val activeDispatcherTag = ThreadLocal<String>()
            val taggingDefaultDispatcher = createTaggingDispatcher(testDispatcher, "default", activeDispatcherTag)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                listOf(
                    EmailSummary(
                        id = "offload-1",
                        accountId = "acc-1",
                        threadId = "thread-offload-1",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Billing",
                        preview = "Old",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "offload-2",
                        accountId = "acc-1",
                        threadId = "thread-offload-1",
                        from = listOf(Address("Bob", "bob@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Billing",
                        preview = "Latest",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                    ),
                )
            val loadGate = CompletableDeferred<Unit>()
            val bodiesById =
                mapOf(
                    "offload-1" to
                        RenderedBody(
                            text = "",
                            html = "<html><body><p>Invoice #100 and INVOICE #200</p></body></html>",
                            hasRemoteContent = false,
                        ),
                    "offload-2" to
                        RenderedBody(
                            text = "",
                            html = "<html><body><p>Latest receipt summary</p></body></html>",
                            hasRemoteContent = false,
                        ),
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId == "offload-1") {
                            loadGate.await()
                        }
                        return bodiesById[emailId] ?: error("Unknown email $emailId")
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val recordedDispatcherTags = mutableListOf<String?>()
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-offload-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = taggingDefaultDispatcher,
                    extractSearchableText = { body ->
                        recordedDispatcherTags.add(activeDispatcherTag.get())
                        extractSearchableBodyText(body)
                    },
                )
            advanceUntilIdle()

            // Start expanding offload-1 while loadGate is suspended so loadBodySuspend is in-flight.
            vm.toggleExpand("offload-1")
            runCurrent()
            assertTrue("offload-1" in vm.uiState.value.loadingBodyIds)

            // Activate findQuery while offload-1 is still loading.
            vm.updateFindQuery("invoice")
            runCurrent()

            // Unblock offload-1 load; loadBodySuspend must strip HTML on defaultDispatcher, not main.
            loadGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(mapOf("offload-1" to 2), vm.uiState.value.findMatchCounts)
            assertTrue("offload-1" in vm.uiState.value.bodies)
            assertTrue(recordedDispatcherTags.isNotEmpty())
            assertTrue(
                "Expected all HTML stripping to run on defaultDispatcher, got=$recordedDispatcherTags",
                recordedDispatcherTags.all { it == "default" },
            )
        }

    @Test
    fun loadBodySuspendRecountsInBackgroundWhenFindQueryChangesMidLoad() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val activeDispatcherTag = ThreadLocal<String>()
            val taggingDefaultDispatcher = createTaggingDispatcher(testDispatcher, "default", activeDispatcherTag)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                listOf(
                    EmailSummary(
                        id = "midchange-1",
                        accountId = "acc-1",
                        threadId = "thread-midchange-1",
                        from = listOf(Address("Alice", "alice@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Billing",
                        preview = "Old",
                        receivedAt = 1_700_000_001_000.0,
                        isSeen = true,
                    ),
                    EmailSummary(
                        id = "midchange-2",
                        accountId = "acc-1",
                        threadId = "thread-midchange-1",
                        from = listOf(Address("Bob", "bob@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Billing",
                        preview = "Latest",
                        receivedAt = 1_700_000_002_000.0,
                        isSeen = true,
                    ),
                )
            val loadGate = CompletableDeferred<Unit>()
            val bodiesById =
                mapOf(
                    "midchange-1" to
                        RenderedBody(
                            text = "",
                            html = "<html><body><p>Draft invoice and final RECEIPT</p></body></html>",
                            hasRemoteContent = false,
                        ),
                    "midchange-2" to
                        RenderedBody(
                            text = "",
                            html = "<html><body><p>Latest summary</p></body></html>",
                            hasRemoteContent = false,
                        ),
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody {
                        if (emailId == "midchange-1") {
                            loadGate.await()
                        }
                        return bodiesById[emailId] ?: error("Unknown email $emailId")
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val recordedDispatcherTags = mutableListOf<String?>()
            var vmRef: ThreadViewModel? = null
            var triggeredMidLoadChange = false
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-midchange-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = taggingDefaultDispatcher,
                    extractSearchableText = { body ->
                        recordedDispatcherTags.add(activeDispatcherTag.get())
                        if (!triggeredMidLoadChange && body.html?.contains("RECEIPT") == true) {
                            triggeredMidLoadChange = true
                            vmRef?.updateFindQuery("receipt")
                        }
                        extractSearchableBodyText(body)
                    },
                )
            vmRef = vm
            advanceUntilIdle()

            vm.toggleExpand("midchange-1")
            runCurrent()
            vm.updateFindQuery("invoice")
            runCurrent()

            loadGate.complete(Unit)
            advanceUntilIdle()

            assertTrue(triggeredMidLoadChange)
            assertEquals("receipt", vm.uiState.value.findQuery)
            assertEquals(mapOf("midchange-1" to 1), vm.uiState.value.findMatchCounts)
            assertTrue("midchange-1" in vm.uiState.value.bodies)
            assertTrue(
                "Expected all HTML stripping on defaultDispatcher, got=$recordedDispatcherTags",
                recordedDispatcherTags.all { it == "default" },
            )
        }

    @Test
    fun editingFindQueryMultipleTimesStripsEachEmailHtmlOnlyOnce() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                (1..4).map { idx ->
                    EmailSummary(
                        id = "cache-$idx",
                        accountId = "acc-1",
                        threadId = "thread-cache-1",
                        from = listOf(Address("Sender $idx", "s$idx@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Quarterly report",
                        preview = "Msg $idx",
                        receivedAt = 1_700_000_000_000.0 + idx * 1_000.0,
                        isSeen = true,
                    )
                }
            val bodiesById =
                mapOf(
                    "cache-1" to RenderedBody(text = "", html = "<p>Quarterly invoice draft</p>", hasRemoteContent = false),
                    "cache-2" to RenderedBody(text = "", html = "<p>Approved invoice and budget</p>", hasRemoteContent = false),
                    "cache-3" to RenderedBody(text = "", html = "<p>General discussion notes</p>", hasRemoteContent = false),
                    "cache-4" to RenderedBody(text = "", html = "<p>Final invoice summary</p>", hasRemoteContent = false),
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody = bodiesById[emailId] ?: error("Unknown email $emailId")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val stripCount = AtomicInteger(0)
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-cache-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                    extractSearchableText = { body ->
                        stripCount.incrementAndGet()
                        extractSearchableBodyText(body)
                    },
                )
            advanceUntilIdle()

            // Edit findQuery 5 times across the same thread.
            listOf("inv", "invo", "invoice", "budget", "quarterly").forEach { query ->
                vm.updateFindQuery(query)
                advanceUntilIdle()
            }

            // Each of the 4 messages must be stripped at most once across all 5 query edits.
            assertEquals(4, stripCount.get())
            assertEquals(mapOf("cache-1" to 1), vm.uiState.value.findMatchCounts)

            // Full thread reload clears the searchable text cache.
            vm.loadThread()
            advanceUntilIdle()
            assertEquals(8, stripCount.get())
        }

    @Test
    fun reindexThreadFindSkipsMailRepositoryBodyReloadForCachedCollapsedMessages() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                (1..4).map { idx ->
                    EmailSummary(
                        id = "cached-collapsed-$idx",
                        accountId = "acc-1",
                        threadId = "thread-cached-collapsed",
                        from = listOf(Address("Sender $idx", "s$idx@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Project",
                        preview = "Msg $idx",
                        receivedAt = 1_700_000_000_000.0 + idx * 1_000.0,
                        isSeen = true,
                    )
                }
            val bodiesById =
                mapOf(
                    "cached-collapsed-1" to RenderedBody(text = "", html = "<p>Alpha invoice</p>", hasRemoteContent = false),
                    "cached-collapsed-2" to RenderedBody(text = "", html = "<p>Beta invoice invoice</p>", hasRemoteContent = false),
                    "cached-collapsed-3" to RenderedBody(text = "", html = "<p>Gamma no hit</p>", hasRemoteContent = false),
                    "cached-collapsed-4" to RenderedBody(text = "", html = "<p>Delta latest</p>", hasRemoteContent = false),
                )
            val gatewayBodyCalls = mutableMapOf<String, AtomicInteger>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody {
                        gatewayBodyCalls.computeIfAbsent(emailId) { AtomicInteger(0) }.incrementAndGet()
                        return bodiesById[emailId] ?: error("Unknown email $emailId")
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            // Pre-populate L1 memory cache for collapsed messages 1 and 2 before opening the thread.
            repo.body("cached-collapsed-1")
            repo.body("cached-collapsed-2")
            assertNotNull(repo.cachedBody("cached-collapsed-1"))
            assertNotNull(repo.cachedBody("cached-collapsed-2"))
            gatewayBodyCalls.clear()

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-cached-collapsed",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            // Only latest (4) is expanded; 1, 2, 3 are collapsed and not in uiState.bodies.
            assertEquals(setOf("cached-collapsed-4"), vm.uiState.value.bodies.keys)
            gatewayBodyCalls.clear()

            vm.updateFindQuery("invoice")
            advanceUntilIdle()

            assertEquals(
                mapOf("cached-collapsed-1" to 1, "cached-collapsed-2" to 2),
                vm.uiState.value.findMatchCounts,
            )
            // Cached collapsed messages 1 & 2 must NOT invoke gateway.body again; only uncached 3 loads.
            assertEquals(0, gatewayBodyCalls["cached-collapsed-1"]?.get() ?: 0)
            assertEquals(0, gatewayBodyCalls["cached-collapsed-2"]?.get() ?: 0)
            assertEquals(1, gatewayBodyCalls["cached-collapsed-3"]?.get() ?: 0)
        }

    @Test
    fun reindexThreadFindKeepsZeroMatchCollapsedBodiesOutOfUiStateAndBatchesUpdates() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val emails =
                (1..7).map { idx ->
                    EmailSummary(
                        id = "batch-$idx",
                        accountId = "acc-1",
                        threadId = "thread-batch-1",
                        from = listOf(Address("Sender $idx", "s$idx@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Sync",
                        preview = "Msg $idx",
                        receivedAt = 1_700_000_000_000.0 + idx * 1_000.0,
                        isSeen = true,
                    )
                }
            val bodiesById =
                mapOf(
                    "batch-1" to RenderedBody(text = "No match here", html = null, hasRemoteContent = false),
                    "batch-2" to RenderedBody(text = "", html = "<p>Target keyword once</p>", hasRemoteContent = false),
                    "batch-3" to RenderedBody(text = "Zero hits three", html = null, hasRemoteContent = false),
                    "batch-4" to RenderedBody(text = "Zero hits four", html = null, hasRemoteContent = false),
                    "batch-5" to RenderedBody(text = "", html = "<p>Keyword and KEYWORD</p>", hasRemoteContent = false),
                    "batch-6" to RenderedBody(text = "Zero hits six", html = null, hasRemoteContent = false),
                    "batch-7" to RenderedBody(text = "Latest keyword", html = null, hasRemoteContent = false),
                )
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody = bodiesById[emailId] ?: error("Unknown email $emailId")
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-batch-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val emissions = mutableListOf<top.xihale.puremail.feature.thread.ThreadUiState>()
            val collector =
                launch(testDispatcher) {
                    vm.uiState.collect { emissions.add(it) }
                }
            runCurrent()
            emissions.clear()

            vm.updateFindQuery("keyword")
            advanceUntilIdle()
            collector.cancel()

            val finalState = vm.uiState.value
            assertEquals(mapOf("batch-2" to 1, "batch-5" to 2, "batch-7" to 1), finalState.findMatchCounts)
            // Zero-match collapsed messages must stay out of uiState.bodies and bodyMeta.
            assertEquals(setOf("batch-7"), finalState.bodies.keys)
            assertEquals(setOf("batch-7"), finalState.bodyMeta.keys)
            // No emission during find should have mutated bodies.
            assertTrue(emissions.all { it.bodies.keys == setOf("batch-7") })
            // Coalesced emissions: query reset + initial count + 1 batched background update (<= 3 vs 14 unbatched).
            assertTrue(
                "Expected <= 3 coalesced emissions during find, got ${emissions.size}",
                emissions.size <= 3,
            )

            // Revealing a matching collapsed message still loads its body into uiState.bodies.
            vm.revealMessageForFind("batch-2")
            advanceUntilIdle()
            assertTrue("batch-2" in vm.uiState.value.bodies)
            assertTrue("batch-2" in vm.uiState.value.expandedEmailIds)
        }

    @Test
    fun threadFindBenchmarkConfirmsReducedStrippingAndStateEmissions() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val messageCount = 12
            val queries = listOf("invo", "invoi", "invoic", "invoice")
            val emails =
                (1..messageCount).map { idx ->
                    EmailSummary(
                        id = "bench-$idx",
                        accountId = "acc-1",
                        threadId = "thread-bench-1",
                        from = listOf(Address("Sender $idx", "s$idx@example.com")),
                        to = listOf(Address("Me", "me@example.com")),
                        subject = "Re: Invoice thread",
                        preview = "Msg $idx",
                        receivedAt = 1_700_000_000_000.0 + idx * 1_000.0,
                        isSeen = true,
                    )
                }
            val htmlTemplate =
                "<html><head><style>.h{color:red}</style></head><body>" +
                    "<div><p>Monthly statement &amp; invoice details.</p></div>".repeat(20) +
                    "</body></html>"
            val zeroMatchHtml =
                "<html><head><style>.h{color:blue}</style></head><body>" +
                    "<div><p>General status update without target term.</p></div>".repeat(20) +
                    "</body></html>"
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun threadEmails(
                        threadId: String,
                        contextMailboxId: String?,
                    ): List<EmailSummary> = emails

                    override suspend fun body(emailId: String): RenderedBody {
                        val idx = emailId.removePrefix("bench-").toInt()
                        val html = if (idx % 3 == 0) htmlTemplate else zeroMatchHtml
                        return RenderedBody(text = "", html = html, hasRemoteContent = false)
                    }
                }
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            repo.boot(prefetchUi = false)

            val stripInvocations = AtomicInteger(0)
            val vm =
                ThreadViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    threadId = "thread-bench-1",
                    mailboxId = "1",
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                    extractSearchableText = { body ->
                        stripInvocations.incrementAndGet()
                        extractSearchableBodyText(body)
                    },
                )
            advanceUntilIdle()

            val stateEmissions = AtomicInteger(0)
            val collector =
                launch(testDispatcher) {
                    vm.uiState.collect { stateEmissions.incrementAndGet() }
                }
            runCurrent()
            stateEmissions.set(0)

            queries.forEach { q ->
                vm.updateFindQuery(q)
                advanceUntilIdle()
            }
            collector.cancel()

            val uncachedBaselineStrips = queries.size * messageCount // 4 * 12 = 48
            val unbatchedBaselineEmissions = queries.size * (1 + 2 * (messageCount - 1)) // 4 * 23 = 92
            val actualStrips = stripInvocations.get()
            val actualEmissions = stateEmissions.get()

            println(
                "ThreadFind benchmark ($messageCount HTML msgs, ${queries.size} query edits): " +
                    "HTML strips $actualStrips vs $uncachedBaselineStrips baseline; " +
                    "uiState emissions $actualEmissions vs $unbatchedBaselineEmissions baseline",
            )

            assertEquals(messageCount, actualStrips)
            assertTrue(actualStrips < uncachedBaselineStrips / 2)
            assertTrue(actualEmissions <= 12)
            assertTrue(actualEmissions < unbatchedBaselineEmissions / 4)
            assertEquals(
                mapOf("bench-3" to 20, "bench-6" to 20, "bench-9" to 20, "bench-12" to 20),
                vm.uiState.value.findMatchCounts,
            )
        }
}
