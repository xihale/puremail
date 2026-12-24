package top.xihale.puremail.data.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.CoreEvent
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticLogStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `redacts passwords, bearer tokens, API keys, email addresses, and subjects before storage and export`() {
        val cacheDir = tempFolder.newFolder("cache-redact")
        var now = 1_700_000_000_000L
        val store =
            DiagnosticLogStore(
                cacheDirectory = cacheDir,
                clock = {
                    now += 1_000L
                    now
                },
            )

        store.record(
            category = DiagnosticCategory.AUTH,
            level = DiagnosticLevel.ERROR,
            message = "network: login failed for alice.secret@example.com password=MySuperSecret99 Authorization: Bearer eyJhbGciOi.payload.sig api_key=sk_live_123456 x-api-key=ak_98765 subject=\"Confidential Q4 Payroll\"",
        )

        val snapshot = store.snapshot.value
        assertEquals(1, snapshot.entryCount)
        val storedMessage = snapshot.entries.single().message

        assertFalse("Raw password must be redacted", storedMessage.contains("MySuperSecret99"))
        assertFalse("Raw bearer token must be redacted", storedMessage.contains("eyJhbGciOi"))
        assertFalse("Raw api_key must be redacted", storedMessage.contains("sk_live_123456"))
        assertFalse("Raw x-api-key must be redacted", storedMessage.contains("ak_98765"))
        assertFalse("Raw email address must be redacted", storedMessage.contains("alice.secret@example.com"))
        assertFalse("Raw subject must be redacted", storedMessage.contains("Confidential Q4 Payroll"))
        assertTrue(storedMessage.contains("[redacted-email]"))
        assertTrue(storedMessage.contains("[redacted]"))

        val accounts =
            listOf(
                Account(
                    id = "acc-1",
                    email = "work.private@company.org",
                    displayName = "Work",
                    username = "work.private@company.org",
                    imap = ServerEndpoint("imap.company.org", 993, Security.TLS),
                    smtp = ServerEndpoint("smtp.company.org", 465, Security.TLS),
                    authentication = Authentication.PASSWORD,
                    color = 0xFF2D7FF9L,
                ),
            )
        val syncStates =
            mapOf<String, SyncStatus>(
                "acc-1" to
                    SyncStatus.Failed(
                        kind = SyncErrorKind.AUTH,
                        message = "server: auth rejected for work.private@company.org token=tok_secret_abc api-key=key_xyz",
                    ),
            )
        val metadata =
            DiagnosticDeviceMetadata(
                appVersionName = "0.0.1-beta.1",
                appVersionCode = 1,
                androidRelease = "15",
                androidSdkInt = 35,
                deviceManufacturer = "Google",
                deviceModel = "Pixel 9",
                debugLoggingEnabled = false,
            )

        val exportFile =
            store.writeExportFile(
                metadata = metadata,
                accounts = accounts,
                syncStates = syncStates,
                authRequiredAccountIds = setOf("acc-1"),
            )
        assertTrue(exportFile.isFile)
        val exported = exportFile.readText(Charsets.UTF_8)

        assertTrue(exported.contains("App version: 0.0.1-beta.1 (1)"))
        assertTrue(exported.contains("Android: 15 (API 35)"))
        assertTrue(exported.contains("Device: Google Pixel 9"))
        assertTrue(exported.contains("Account #1 (PASSWORD): AUTH_REQUIRED"))
        assertFalse("Export must never contain account email", exported.contains("work.private@company.org"))
        assertFalse("Export must never contain raw token", exported.contains("tok_secret_abc"))
        assertFalse("Export must never contain raw api-key", exported.contains("key_xyz"))
        assertFalse("Export must never contain raw password", exported.contains("MySuperSecret99"))
        assertFalse("Export must never contain raw subject", exported.contains("Confidential Q4 Payroll"))
    }

    @Test
    fun `ring buffer enforces both entry count and byte size bounds`() {
        var now = 1_700_000_000_000L
        val countBounded =
            DiagnosticLogStore(
                maxEntries = 10,
                maxBytes = 256L * 1024L,
                clock = {
                    now += 100L
                    now
                },
            )
        for (i in 1..25) {
            countBounded.record(DiagnosticCategory.SYNC, DiagnosticLevel.WARN, "sync warning #$i")
        }
        assertEquals(10, countBounded.snapshot.value.entryCount)
        assertEquals(
            "sync warning #16",
            countBounded.snapshot.value.entries
                .first()
                .message,
        )
        assertEquals(
            "sync warning #25",
            countBounded.snapshot.value.entries
                .last()
                .message,
        )

        val byteBounded =
            DiagnosticLogStore(
                maxEntries = 500,
                maxBytes = 512L,
                clock = {
                    now += 100L
                    now
                },
            )
        for (i in 1..40) {
            byteBounded.record(
                DiagnosticCategory.NETWORK,
                DiagnosticLevel.ERROR,
                "connection timeout on retry attempt #$i with extra diagnostic context",
            )
        }
        assertTrue(byteBounded.snapshot.value.totalBytes <= 512L)
        assertTrue(byteBounded.snapshot.value.entryCount in 1..10)
    }

    @Test
    fun `debug logging toggle gates verbose DEBUG events while always capturing errors`() {
        val store = DiagnosticLogStore()
        assertFalse(store.isVerboseEnabled())

        store.record(DiagnosticCategory.SYNC, DiagnosticLevel.DEBUG, "Verbose sync start")
        assertEquals(0, store.snapshot.value.entryCount)

        store.record(DiagnosticCategory.SYNC, DiagnosticLevel.ERROR, "IMAP socket closed")
        assertEquals(1, store.snapshot.value.entryCount)

        store.setVerboseEnabled(true)
        store.record(DiagnosticCategory.SYNC, DiagnosticLevel.DEBUG, "Verbose sync completed")
        assertEquals(2, store.snapshot.value.entryCount)
        assertEquals(
            "Verbose sync completed",
            store.snapshot.value.entries
                .last()
                .message,
        )
    }

    @Test
    fun `clear removes all buffered entries from memory and cache files`() {
        val cacheDir = tempFolder.newFolder("cache-clear")
        val store = DiagnosticLogStore(cacheDirectory = cacheDir)
        store.setVerboseEnabled(true)
        store.record(DiagnosticCategory.BACKUP, DiagnosticLevel.INFO, "Backup completed")

        val metadata =
            DiagnosticDeviceMetadata(
                appVersionName = "0.0.1-beta.1",
                appVersionCode = 1,
                androidRelease = "15",
                androidSdkInt = 35,
                deviceManufacturer = "Google",
                deviceModel = "Pixel 9",
                debugLoggingEnabled = true,
            )
        val exportFile =
            store.writeExportFile(
                metadata = metadata,
                accounts = emptyList(),
                syncStates = emptyMap(),
                authRequiredAccountIds = emptySet(),
            )
        val diagnosticsDir = File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS)
        assertTrue(exportFile.exists())
        assertTrue(diagnosticsDir.listFiles()?.isNotEmpty() == true)
        assertEquals(1, store.snapshot.value.entryCount)
        assertTrue(store.snapshot.value.totalBytes > 0L)

        store.clear()

        assertEquals(0, store.snapshot.value.entryCount)
        assertEquals(0L, store.snapshot.value.totalBytes)
        runBlocking { store.awaitPendingIo() }
        assertFalse(exportFile.exists())
        assertTrue(diagnosticsDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `construction performs zero synchronous disk reads and hydrates asynchronously`() =
        runTest {
            val cacheDir = tempFolder.newFolder("cache-async-init")
            val diagnosticsDir = File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS).apply { mkdirs() }
            val logFile = File(diagnosticsDir, DiagnosticLogStore.RING_BUFFER_FILENAME)
            logFile.writeText(
                listOf(
                    "[2026-01-01T00:00:01Z] [INFO] [SYNC] prior event 1",
                    "[2026-01-01T00:00:02Z] [WARN] [NETWORK] prior event 2",
                    "[2026-01-01T00:00:03Z] [ERROR] [AUTH] prior event 3",
                ).joinToString("\n"),
                Charsets.UTF_8,
            )

            val dispatcher = StandardTestDispatcher(testScheduler)
            val store =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 50L,
                )

            // No disk read has run yet on the calling thread.
            assertEquals(0, store.snapshot.value.entryCount)
            assertEquals(0L, store.snapshot.value.totalBytes)

            advanceUntilIdle()
            store.awaitPendingIo()

            assertEquals(3, store.snapshot.value.entryCount)
            assertEquals(
                listOf("prior event 1", "prior event 2", "prior event 3"),
                store.snapshot.value.entries
                    .map { it.message },
            )
        }

    @Test
    fun `events recorded before hydration completes merge chronologically after hydrated entries`() =
        runTest {
            val cacheDir = tempFolder.newFolder("cache-merge")
            val diagnosticsDir = File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS).apply { mkdirs() }
            val logFile = File(diagnosticsDir, DiagnosticLogStore.RING_BUFFER_FILENAME)
            logFile.writeText(
                listOf(
                    "[2026-01-01T00:00:01Z] [INFO] [SYNC] hydrated-1",
                    "[2026-01-01T00:00:02Z] [INFO] [SYNC] hydrated-2",
                    "[2026-01-01T00:00:03Z] [INFO] [SYNC] hydrated-3",
                    "[2026-01-01T00:00:04Z] [INFO] [SYNC] hydrated-4",
                ).joinToString("\n"),
                Charsets.UTF_8,
            )

            var now = 1_767_225_605_000L
            val dispatcher = StandardTestDispatcher(testScheduler)
            val store =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    maxEntries = 5,
                    maxBytes = 256L * 1024L,
                    clock = {
                        now += 1_000L
                        now
                    },
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 50L,
                )

            // Record before background hydration runs.
            store.record(DiagnosticCategory.SYNC, DiagnosticLevel.INFO, "live-5")
            store.record(DiagnosticCategory.SYNC, DiagnosticLevel.INFO, "live-6")

            assertEquals(
                listOf("live-5", "live-6"),
                store.snapshot.value.entries
                    .map { it.message },
            )

            advanceUntilIdle()
            store.awaitPendingIo()

            assertEquals(
                listOf("hydrated-2", "hydrated-3", "hydrated-4", "live-5", "live-6"),
                store.snapshot.value.entries
                    .map { it.message },
            )

            // Verify persisted file reloads cleanly in a new store instance.
            val reloaded =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    maxEntries = 5,
                    maxBytes = 256L * 1024L,
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 50L,
                )
            advanceUntilIdle()
            reloaded.awaitPendingIo()

            assertEquals(
                listOf("hydrated-2", "hydrated-3", "hydrated-4", "live-5", "live-6"),
                reloaded.snapshot.value.entries
                    .map { it.message },
            )
        }

    @Test
    fun `append-only batches coalesce writes and trigger atomic compaction above 2x bounds`() =
        runTest {
            val cacheDir = tempFolder.newFolder("cache-compact")
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 1_700_000_000_000L
            val store =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    maxEntries = 10,
                    maxBytes = 256L * 1024L,
                    clock = {
                        now += 1_000L
                        now
                    },
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 50L,
                )

            // Flush three batches of 5 entries (15 total <= 2 * 10): should append without compacting.
            for (batch in 0 until 3) {
                for (i in 1..5) {
                    val idx = batch * 5 + i
                    store.record(DiagnosticCategory.SYNC, DiagnosticLevel.INFO, "event-$idx")
                }
                advanceUntilIdle()
                store.awaitPendingIo()
            }

            val logFile =
                File(
                    File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS),
                    DiagnosticLogStore.RING_BUFFER_FILENAME,
                )
            val tmpFile =
                File(
                    File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS),
                    "${DiagnosticLogStore.RING_BUFFER_FILENAME}.tmp",
                )
            assertTrue(logFile.isFile)
            assertEquals(15, logFile.readLines(Charsets.UTF_8).count { it.isNotBlank() })
            assertEquals(10, store.snapshot.value.entryCount)

            // Exceed 2 * maxEntries (20) to trigger atomic compaction.
            for (idx in 16..21) {
                store.record(DiagnosticCategory.SYNC, DiagnosticLevel.INFO, "event-$idx")
            }
            advanceUntilIdle()
            store.awaitPendingIo()

            assertFalse("Compaction temp file must not remain on disk", tmpFile.exists())
            val compactedLines = logFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertEquals(10, compactedLines.size)
            assertEquals(
                store.snapshot.value.entries
                    .map { it.formatLine() },
                compactedLines,
            )

            // Verify byte-threshold compaction as well.
            val byteCacheDir = tempFolder.newFolder("cache-compact-bytes")
            val byteStore =
                DiagnosticLogStore(
                    cacheDirectory = byteCacheDir,
                    maxEntries = 500,
                    maxBytes = 256L,
                    clock = {
                        now += 1_000L
                        now
                    },
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 50L,
                )
            var compactionObserved = false
            var previousSize = 0L
            for (i in 1..20) {
                byteStore.record(
                    DiagnosticCategory.NETWORK,
                    DiagnosticLevel.ERROR,
                    "connection timeout on retry #$i with diagnostic detail",
                )
                advanceUntilIdle()
                byteStore.awaitPendingIo()
                val byteLogFile =
                    File(
                        File(byteCacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS),
                        DiagnosticLogStore.RING_BUFFER_FILENAME,
                    )
                val currentSize = byteLogFile.length()
                assertTrue(currentSize <= 512L)
                if (currentSize < previousSize) {
                    compactionObserved = true
                    assertTrue(currentSize <= 256L)
                    assertEquals(
                        byteStore.snapshot.value.entries
                            .map { it.formatLine() },
                        byteLogFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() },
                    )
                }
                previousSize = currentSize
            }
            assertTrue("Expected byte-threshold compaction to trigger at least once", compactionObserved)
        }

    @Test
    fun `500-entry burst persists linearly without quadratic rewrite amplification`() =
        runTest {
            val cacheDir = tempFolder.newFolder("cache-burst")
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 1_700_000_000_000L
            val store =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    maxEntries = DiagnosticLogStore.DEFAULT_MAX_ENTRIES,
                    maxBytes = DiagnosticLogStore.DEFAULT_MAX_BYTES,
                    clock = {
                        now += 10L
                        now
                    },
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 100L,
                )

            for (i in 1..500) {
                store.record(DiagnosticCategory.SYNC, DiagnosticLevel.WARN, "sync retry attempt #$i")
            }

            // All 500 entries are available in memory immediately before disk flush runs.
            assertEquals(500, store.snapshot.value.entryCount)

            advanceUntilIdle()
            store.awaitPendingIo()

            val logFile =
                File(
                    File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS),
                    DiagnosticLogStore.RING_BUFFER_FILENAME,
                )
            assertTrue(logFile.isFile)
            val lines = logFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertEquals(500, lines.size)
            assertEquals(store.snapshot.value.totalBytes, logFile.length())
            assertTrue(logFile.length() <= DiagnosticLogStore.DEFAULT_MAX_BYTES)
        }

    @Test
    fun `clear during pending hydration and queued appends never resurrects deleted entries`() =
        runTest {
            val cacheDir = tempFolder.newFolder("cache-clear-race")
            val diagnosticsDir = File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS).apply { mkdirs() }
            val logFile = File(diagnosticsDir, DiagnosticLogStore.RING_BUFFER_FILENAME)
            logFile.writeText(
                listOf(
                    "[2026-01-01T00:00:01Z] [INFO] [SYNC] stale-1",
                    "[2026-01-01T00:00:02Z] [INFO] [SYNC] stale-2",
                ).joinToString("\n"),
                Charsets.UTF_8,
            )

            val dispatcher = StandardTestDispatcher(testScheduler)
            val store =
                DiagnosticLogStore(
                    cacheDirectory = cacheDir,
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                    flushDelayMs = 100L,
                )

            // Queue live entries while hydration is still pending.
            store.record(DiagnosticCategory.SYNC, DiagnosticLevel.INFO, "queued-before-clear")
            assertEquals(1, store.snapshot.value.entryCount)

            // Clear while both hydration and batched append are pending.
            store.clear()
            assertEquals(0, store.snapshot.value.entryCount)
            assertEquals(0L, store.snapshot.value.totalBytes)

            advanceUntilIdle()
            store.awaitPendingIo()

            assertEquals(0, store.snapshot.value.entryCount)
            assertEquals(0L, store.snapshot.value.totalBytes)
            assertTrue(diagnosticsDir.listFiles().orEmpty().isEmpty())

            // Subsequent records after clear persist cleanly.
            store.record(DiagnosticCategory.APP, DiagnosticLevel.INFO, "after-clear")
            advanceUntilIdle()
            store.awaitPendingIo()

            assertEquals(
                listOf("after-clear"),
                store.snapshot.value.entries
                    .map { it.message },
            )
            assertEquals(1, logFile.readLines(Charsets.UTF_8).count { it.isNotBlank() })
        }

    @Test
    fun `writeExportFile awaits in-flight hydration so prior session logs are included`() {
        val cacheDir = tempFolder.newFolder("cache-export-hydrate")
        val diagnosticsDir = File(cacheDir, DiagnosticLogStore.DIR_DIAGNOSTICS).apply { mkdirs() }
        val logFile = File(diagnosticsDir, DiagnosticLogStore.RING_BUFFER_FILENAME)
        logFile.writeText(
            "[2026-01-01T00:00:01Z] [ERROR] [SYNC] prior session network timeout\n",
            Charsets.UTF_8,
        )

        val gate = CountDownLatch(1)
        val gatedDispatcher =
            object : CoroutineDispatcher() {
                private var gatedFirst = false

                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    val shouldGate =
                        synchronized(this) {
                            if (!gatedFirst) {
                                gatedFirst = true
                                true
                            } else {
                                false
                            }
                        }
                    Dispatchers.IO.dispatch(context) {
                        if (shouldGate) {
                            gate.await(5, TimeUnit.SECONDS)
                        }
                        block.run()
                    }
                }
            }

        val store =
            DiagnosticLogStore(
                cacheDirectory = cacheDir,
                ioDispatcher = gatedDispatcher,
                flushDelayMs = 50L,
            )

        // Hydration has not completed yet because the gate is closed.
        assertEquals(0, store.snapshot.value.entryCount)

        // Release the gate from a background thread shortly after export starts awaiting hydration.
        val releaseThread =
            Thread {
                Thread.sleep(30L)
                gate.countDown()
            }
        releaseThread.start()

        val metadata =
            DiagnosticDeviceMetadata(
                appVersionName = "0.0.1-beta.1",
                appVersionCode = 1,
                androidRelease = "15",
                androidSdkInt = 35,
                deviceManufacturer = "Google",
                deviceModel = "Pixel 9",
                debugLoggingEnabled = false,
            )
        val exportFile =
            store.writeExportFile(
                metadata = metadata,
                accounts = emptyList(),
                syncStates = emptyMap(),
                authRequiredAccountIds = emptySet(),
            )
        releaseThread.join(5_000L)

        val exportedText = exportFile.readText(Charsets.UTF_8)
        assertTrue(
            "Export must include prior-session log after awaiting hydration",
            exportedText.contains("prior session network timeout"),
        )
    }

    @Test
    fun `MailRepository records redacted sync and auth events into DiagnosticLogStore`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val undo = UndoManager(backgroundScope)
            val logStore = DiagnosticLogStore()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = secrets,
                    settingsRepository = settings,
                    undoManager = undo,
                    scope = backgroundScope,
                    diagnosticLogStore = logStore,
                )

            repo.boot()
            runCurrent()

            gateway.emitEvent(
                CoreEvent.SyncState(
                    accountId = "acc-1",
                    status =
                        SyncStatus.Failed(
                            kind = SyncErrorKind.NETWORK,
                            message = "IMAP timeout for alice@example.com password=hunter2",
                        ),
                ),
            )
            gateway.emitEvent(CoreEvent.AuthRequired("acc-2"))
            runCurrent()

            val entries = logStore.snapshot.value.entries
            assertTrue("Expected sync failure and auth required entries", entries.size >= 2)
            val syncFailureEntry = entries.firstOrNull { it.category == DiagnosticCategory.NETWORK }
            assertNotNull(syncFailureEntry)
            assertFalse(syncFailureEntry!!.message.contains("alice@example.com"))
            assertFalse(syncFailureEntry.message.contains("hunter2"))
            assertTrue(syncFailureEntry.message.contains("[redacted-email]"))
            assertTrue(syncFailureEntry.message.contains("[redacted]"))
            assertTrue(entries.any { it.category == DiagnosticCategory.AUTH && it.level == DiagnosticLevel.WARN })
        }

    @Test
    fun `SupportLinks builds prefilled GitHub bug report URL and environment summary`() {
        val url =
            SupportLinks.buildBugReportUrl(
                versionName = "0.0.1-beta.1",
                versionCode = 1,
                androidRelease = "15",
                androidSdkInt = 35,
                deviceManufacturer = "Google",
                deviceModel = "Pixel 9",
            )
        assertTrue(url.startsWith(SupportLinks.ISSUES_BASE_URL))
        val decoded = URLDecoder.decode(url, Charsets.UTF_8.name())
        assertTrue(decoded.contains("PureMail: v0.0.1-beta.1 (1)"))
        assertTrue(decoded.contains("Android: 15 (API 35)"))
        assertTrue(decoded.contains("Device: Google Pixel 9"))

        val summary =
            SupportLinks.buildEnvironmentSummary(
                versionName = "0.0.1-beta.1",
                versionCode = 1,
                androidRelease = "15",
                androidSdkInt = 35,
                deviceManufacturer = "Google",
                deviceModel = "Pixel 9",
                accountCount = 2,
                debugLoggingEnabled = true,
            )
        assertTrue(summary.contains("PureMail v0.0.1-beta.1 (1)"))
        assertTrue(summary.contains("Android 15 (API 35)"))
        assertTrue(summary.contains("Accounts: 2"))
        assertTrue(summary.contains("Debug logging: enabled"))

        assertEquals("0 KB", SupportLinks.formatByteSize(0L))
        assertEquals("1 KB", SupportLinks.formatByteSize(500L))
        assertEquals("18 KB", SupportLinks.formatByteSize(18_432L))
    }
}
