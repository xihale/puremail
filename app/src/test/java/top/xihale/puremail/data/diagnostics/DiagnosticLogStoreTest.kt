package top.xihale.puremail.data.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        assertFalse(exportFile.exists())
        assertTrue(diagnosticsDir.listFiles().orEmpty().isEmpty())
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
