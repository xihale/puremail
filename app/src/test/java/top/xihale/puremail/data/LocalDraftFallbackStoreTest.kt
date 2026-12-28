package top.xihale.puremail.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
class LocalDraftFallbackStoreTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun `file store persists drafts across reload and deduplicates by id and draftEmailId`() =
        runTest(testDispatcher) {
            val dir = createTempDirectory("puremail-draft-fallback-test").toFile()
            try {
                val store1 = FileLocalDraftFallbackStore(dir)
                val first =
                    LocalFallbackDraft(
                        id = "local-1",
                        accountId = "acc-1",
                        to = listOf(SerializableAddress("Alice", "alice@example.com")),
                        subject = "Offline v1",
                        body = "First version",
                        quotedText = "> quoted",
                        inReplyToEmailId = "105",
                        draftEmailId = "draft-42",
                        attachments = listOf(SerializableAttachment("/tmp/a.pdf", "a.pdf", "application/pdf")),
                        updatedAtMs = 1_000L,
                    )
                store1.upsert(first)
                assertEquals(1, store1.drafts.value.size)

                // Upserting a new local ID with the same (accountId, draftEmailId) deduplicates.
                val replacement =
                    first.copy(
                        id = "local-2",
                        subject = "Offline v2",
                        body = "Second version",
                        updatedAtMs = 2_000L,
                    )
                store1.upsert(replacement)
                assertEquals(1, store1.drafts.value.size)
                assertEquals(
                    "local-2",
                    store1.drafts.value
                        .first()
                        .id,
                )

                // Simulate process restart with a fresh FileLocalDraftFallbackStore pointing to the same dir.
                val store2 = FileLocalDraftFallbackStore(dir)
                val reloaded = store2.load()
                assertEquals(1, reloaded.size)
                val entry = reloaded.first()
                assertEquals("local-2", entry.id)
                assertEquals("acc-1", entry.accountId)
                assertEquals("Offline v2", entry.subject)
                assertEquals("Second version", entry.body)
                assertEquals("> quoted", entry.quotedText)
                assertEquals("105", entry.inReplyToEmailId)
                assertEquals("draft-42", entry.draftEmailId)
                assertEquals(listOf("a.pdf"), entry.attachments.map { it.filename })

                // Removing by server draftEmailId clears the entry and deletes the backing file.
                store2.removeMatching(accountId = "acc-1", draftEmailId = "draft-42")
                assertTrue(store2.drafts.value.isEmpty())
                assertFalse(File(dir, FileLocalDraftFallbackStore.DEFAULT_FILE_NAME).exists())
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `drainLocalFallbackDrafts replays queued drafts, deduplicates concurrent calls, and retains on failure`() =
        runTest(testDispatcher) {
            val dir = createTempDirectory("puremail-draft-drain-test").toFile()
            try {
                val baseGateway = FakeMailCoreGateway(seedSampleData = true)
                val failSaves = AtomicBoolean(true)
                val saveCallCount = AtomicInteger(0)
                val gate = CompletableDeferred<Unit>()
                val gateFirstSave = AtomicBoolean(false)

                val flakyGateway =
                    object : MailCoreGateway by baseGateway {
                        override suspend fun saveDraft(draft: Draft) {
                            saveCallCount.incrementAndGet()
                            if (gateFirstSave.compareAndSet(true, false)) {
                                gate.await()
                            }
                            if (failSaves.get()) {
                                throw MailCoreException.InvalidInput("no drafts mailbox")
                            }
                            baseGateway.saveDraft(draft)
                        }
                    }

                val store = FileLocalDraftFallbackStore(dir)
                val entry =
                    LocalFallbackDraft(
                        id = "local-offline-1",
                        accountId = "acc-1",
                        to = listOf(SerializableAddress(null, "maya@design.studio")),
                        subject = "Queued offline",
                        body = "Will sync once online",
                        draftEmailId = "draft-99",
                        updatedAtMs = 5_000L,
                    )
                store.upsert(entry)

                val settings = InMemorySettingsRepository()
                val repo =
                    MailRepository(
                        gateway = flakyGateway,
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        ioDispatcher = testDispatcher,
                        localDraftFallbackStore = store,
                    )
                repo.boot()
                advanceUntilIdle()

                // While offline/missing Drafts mailbox, drain keeps the entry intact.
                assertEquals(0, repo.drainLocalFallbackDrafts())
                assertEquals(1, repo.localFallbackDrafts.value.size)
                assertEquals(0, baseGateway.savedDrafts.size)

                // Recover connectivity and trigger two concurrent drains; mutex ensures only one replay.
                failSaves.set(false)
                saveCallCount.set(0)
                gateFirstSave.set(true)

                val d1 = async { repo.drainLocalFallbackDrafts() }
                val d2 = async { repo.drainLocalFallbackDrafts() }
                advanceUntilIdle()
                gate.complete(Unit)
                val results = awaitAll(d1, d2)

                assertEquals(1, results.sum())
                assertEquals(1, saveCallCount.get())
                assertEquals(1, baseGateway.savedDrafts.size)
                assertEquals("draft-99", baseGateway.savedDrafts.first().draftEmailId)
                assertEquals("Queued offline", baseGateway.savedDrafts.first().subject)
                assertTrue(repo.localFallbackDrafts.value.isEmpty())
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `refreshAccountsAndMailboxes and onForeground trigger local fallback draft drain`() =
        runTest {
            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val store = InMemoryLocalDraftFallbackStore()
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = baseGateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    localDraftFallbackStore = store,
                )
            repo.boot()
            advanceUntilIdle()

            // 1. Trigger via refreshAccountsAndMailboxes
            repo.saveLocalFallbackDraft(
                LocalFallbackDraft(
                    id = "local-refresh",
                    accountId = "acc-1",
                    subject = "Drain on refresh",
                    body = "Body 1",
                    updatedAtMs = 1_000L,
                ),
            )
            repo.refreshAccountsAndMailboxes()
            advanceUntilIdle()
            assertTrue(repo.localFallbackDrafts.value.isEmpty())
            assertEquals(listOf("Drain on refresh"), baseGateway.savedDrafts.map { it.subject })

            // 2. Trigger via onForeground
            repo.saveLocalFallbackDraft(
                LocalFallbackDraft(
                    id = "local-foreground",
                    accountId = "acc-1",
                    subject = "Drain on foreground",
                    body = "Body 2",
                    updatedAtMs = 2_000L,
                ),
            )
            baseGateway.onBackground()
            assertFalse(baseGateway.isForeground)
            repo.onForeground()
            testScheduler.runCurrent()
            assertTrue("gateway.onForeground should have run", baseGateway.isForeground)
            assertEquals(
                "expected local drafts to drain onForeground; savedDrafts=${baseGateway.savedDrafts.map { it.subject }}",
                emptyList<LocalFallbackDraft>(),
                repo.localFallbackDrafts.value,
            )
            assertEquals(listOf("Drain on refresh", "Drain on foreground"), baseGateway.savedDrafts.map { it.subject })
        }

    @Test
    fun `followUpAtMillis persists across reload and toCoreDraft while legacy JSON defaults to null`() =
        runTest(testDispatcher) {
            val dir = createTempDirectory("puremail-draft-followup-test").toFile()
            try {
                val followUpAt = 1_900_000_000_000L
                val store1 = FileLocalDraftFallbackStore(dir)
                val withFollowUp =
                    LocalFallbackDraft(
                        id = "local-fu-1",
                        accountId = "acc-1",
                        subject = "Check in",
                        body = "Following up",
                        followUpAtMillis = followUpAt,
                        updatedAtMs = 3_000L,
                    )
                store1.upsert(withFollowUp)

                val reloaded = FileLocalDraftFallbackStore(dir).load().single()
                assertEquals(followUpAt, reloaded.followUpAtMillis)
                assertEquals(followUpAt, reloaded.toCoreDraft().followUpAt)

                // Legacy JSON without followUpAtMillis field deserializes cleanly to null.
                val legacyFile = File(dir, FileLocalDraftFallbackStore.DEFAULT_FILE_NAME)
                legacyFile.writeText(
                    """[{"id":"legacy-1","accountId":"acc-1","subject":"Old draft","body":"Hello","updatedAtMs":1000}]""",
                )
                val legacyLoaded = FileLocalDraftFallbackStore(dir).load().single()
                assertEquals("legacy-1", legacyLoaded.id)
                assertNull(legacyLoaded.followUpAtMillis)
                assertNull(legacyLoaded.toCoreDraft().followUpAt)
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test
    fun `buildDraftPayload emits bodyHtml for formatted signature on plain body, respects placement, and validates replyTo`() {
        val draft =
            buildDraftPayload(
                accountId = "acc-1",
                from = Address("Alex", "alex@studio.io"),
                replyTo = Address(null, "replies@studio.io"),
                to = listOf(Address(null, "maya@studio.io")),
                cc = emptyList(),
                bcc = emptyList(),
                subject = "Hello",
                body = "Plain body without markdown",
                signature = "**Alex Rivera**\n[studio.io](https://studio.io)",
                signaturePlacement = SignaturePlacement.BELOW_QUOTE,
                includeSentFromFooter = false,
                quotedText = "On Mon, Maya wrote:\n> Hi",
                inReplyToEmailId = null,
                attachments = emptyList(),
                draftEmailId = null,
                followUpAt = null,
            )

        assertEquals("replies@studio.io", draft.replyTo?.email)
        assertTrue("Formatted signature should trigger HTML part even on plain body", draft.bodyHtml != null)
        val html = draft.bodyHtml.orEmpty()
        assertTrue(html.contains("<strong>Alex Rivera</strong>"))
        assertTrue(html.indexOf("<blockquote") < html.indexOf("data-puremail-signature=\"true\""))
        assertTrue(
            "Plain text body should place signature below quote",
            draft.bodyText.indexOf("On Mon, Maya wrote:") < draft.bodyText.indexOf("-- \nAlex Rivera"),
        )
        assertFalse("Plain text signature should strip markdown markers", draft.bodyText.contains("**Alex Rivera**"))

        val invalidReplyToDraft =
            buildDraftPayload(
                accountId = "acc-1",
                from = Address("Alex", "alex@studio.io"),
                replyTo = Address(null, "not-an-email"),
                to = emptyList(),
                cc = emptyList(),
                bcc = emptyList(),
                subject = "Test",
                body = "Hi",
                signature = "",
                includeSentFromFooter = false,
                quotedText = null,
                inReplyToEmailId = null,
                attachments = emptyList(),
                draftEmailId = null,
                followUpAt = null,
            )
        assertNull("Invalid Reply-To address must be dropped before building Draft", invalidReplyToDraft.replyTo)
    }
}
