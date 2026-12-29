package top.xihale.puremail.feature.thread

import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.SavedAttachmentResult
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BulkAttachmentExporterTest {
    @Test
    fun exportEmailAttachments_reusesAttachmentsCacheDirTouchesFilesAndPreservesCache() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cacheDir = Files.createTempDirectory("puremail-att-cache").toFile()
            val emlTempRoot = Files.createTempDirectory("puremail-eml-temp").toFile()
            val touchedPaths = mutableListOf<String>()
            val capturedDirs = mutableListOf<String>()
            val exportedNames = mutableListOf<String>()
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "report.pdf", mimeType = "application/pdf", size = 1024.0),
                    Attachment(index = 1, filename = "chart.png", mimeType = "image/png", size = 512.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        capturedDirs += directory
                        return indices.map { idx ->
                            val att = attachments.first { it.index == idx }
                            val subDir = File(directory, "$emailId-$idx").apply { mkdirs() }
                            val file = File(subDir, att.filename).apply { writeText("cached-$idx") }
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempRoot },
                    touchAttachmentFile = { path -> touchedPaths += path },
                    defaultExportToDownloads = { sourcePath, filename, _ ->
                        assertTrue(File(sourcePath).exists())
                        exportedNames += filename
                        Result.success(filename)
                    },
                    ioDispatcher = testDispatcher,
                )

            try {
                exporter.events.test {
                    assertTrue(exporter.exportEmailAttachments("email-1", attachments))
                    advanceUntilIdle()

                    val event = awaitItem()
                    assertEquals(BulkAttachmentExportKey.Email("email-1"), event.key)
                    assertEquals(2, event.savedCount)
                    assertEquals(2, event.totalCount)
                    assertTrue(event.failures.isEmpty())
                    assertFalse(event.wasCancelled)
                    cancelAndIgnoreRemainingEvents()
                }

                assertEquals(listOf(cacheDir.absolutePath), capturedDirs)
                assertEquals(listOf("report.pdf", "chart.png"), exportedNames)
                assertEquals(2, touchedPaths.size)
                assertTrue(
                    "Expected cached files to remain in cacheDir/attachments after export",
                    touchedPaths.all { File(it).exists() },
                )
                assertTrue(exporter.activeExports.value.isEmpty())
            } finally {
                cacheDir.deleteRecursively()
                emlTempRoot.deleteRecursively()
            }
        }

    @Test
    fun exportEmlAttachments_cleansUpTransientRunDirOnSuccessAndCancellation() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cacheDir = Files.createTempDirectory("puremail-att-cache").toFile()
            val emlTempRoot = Files.createTempDirectory("puremail-eml-temp").toFile()
            val capturedRunDirs = mutableListOf<File>()
            val secondFileGate = CompletableDeferred<Unit>()
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 200.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachmentsFromFile(
                        path: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        val runDir = File(directory).apply { mkdirs() }
                        capturedRunDirs += runDir
                        return indices.map { idx ->
                            val file = File(runDir, "att-$idx.pdf").apply { writeText("eml-$idx") }
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempRoot },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ ->
                        if (filename == "b.pdf") {
                            secondFileGate.await()
                        }
                        Result.success(filename)
                    },
                    ioDispatcher = testDispatcher,
                )

            try {
                val key = BulkAttachmentExportKey.EmlFile("/tmp/sample.eml")
                exporter.events.test {
                    assertTrue(exporter.exportEmlAttachments("/tmp/sample.eml", attachments))
                    runCurrent()

                    val inFlightProgress = exporter.activeExports.value[key]
                    assertNotNull(inFlightProgress)
                    assertEquals(1, inFlightProgress!!.completedCount)
                    assertEquals(2, inFlightProgress.totalCount)
                    assertFalse(inFlightProgress.isCancelling)

                    assertTrue(exporter.cancel(key))
                    assertTrue(exporter.activeExports.value[key]?.isCancelling == true)
                    advanceUntilIdle()

                    val cancelEvent = awaitItem()
                    assertTrue(cancelEvent.wasCancelled)
                    assertEquals(1, cancelEvent.savedCount)
                    assertEquals(2, cancelEvent.totalCount)
                    assertTrue(cancelEvent.failures.isEmpty())
                    cancelAndIgnoreRemainingEvents()
                }

                assertEquals(1, capturedRunDirs.size)
                assertFalse("Expected transient EML runDir to be deleted on cancel", capturedRunDirs.first().exists())
                assertNull(exporter.activeExports.value[key])
            } finally {
                cacheDir.deleteRecursively()
                emlTempRoot.deleteRecursively()
            }
        }

    @Test
    fun exportEmailAttachments_guardsDuplicateConcurrentExportsPerKey() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cacheDir = Files.createTempDirectory("puremail-att-cache").toFile()
            val emlTempRoot = Files.createTempDirectory("puremail-eml-temp").toFile()
            val gate = CompletableDeferred<Unit>()
            val saveCalls = AtomicInteger(0)
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 200.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        saveCalls.incrementAndGet()
                        gate.await()
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            val file = File(dir, "file-$idx.pdf").apply { writeText("ok") }
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempRoot },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ -> Result.success(filename) },
                    ioDispatcher = testDispatcher,
                )

            try {
                assertTrue(exporter.exportEmailAttachments("email-dup", attachments))
                runCurrent()
                assertFalse(exporter.exportEmailAttachments("email-dup", attachments))
                assertEquals(1, saveCalls.get())

                gate.complete(Unit)
                runCurrent()

                assertEquals(1, saveCalls.get())
                assertEquals(emptyMap<BulkAttachmentExportKey, BulkAttachmentExportProgress>(), exporter.activeExports.value)
            } finally {
                cacheDir.deleteRecursively()
                emlTempRoot.deleteRecursively()
            }
        }

    @Test
    fun partialFailureRecordsNamedLocalizedErrorsAndRetryExportsOnlyFailedIndices() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cacheDir = Files.createTempDirectory("puremail-att-cache").toFile()
            val emlTempRoot = Files.createTempDirectory("puremail-eml-temp").toFile()
            val requestedIndices = mutableListOf<List<Int>>()
            val exportedFilenames = mutableListOf<String>()
            var failIndex1 = true
            var failIndex2Export = true
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "ok.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "missing.pdf", mimeType = "application/pdf", size = 200.0),
                    Attachment(index = 2, filename = "disk-full.pdf", mimeType = "application/pdf", size = 300.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        requestedIndices += indices
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            if (idx == 1 && failIndex1) {
                                SavedAttachmentResult(index = idx, error = "network: connection reset")
                            } else {
                                val file = File(dir, "file-$idx.pdf").apply { writeText("payload-$idx") }
                                SavedAttachmentResult(index = idx, path = file.absolutePath)
                            }
                        }
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempRoot },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ ->
                        exportedFilenames += filename
                        if (filename == "disk-full.pdf" && failIndex2Export) {
                            Result.failure(IOException("ENOSPC"))
                        } else {
                            Result.success(filename)
                        }
                    },
                    ioDispatcher = testDispatcher,
                )

            try {
                val key = BulkAttachmentExportKey.Email("email-partial")
                exporter.events.test {
                    assertTrue(exporter.exportEmailAttachments("email-partial", attachments))
                    advanceUntilIdle()

                    val firstEvent = awaitItem()
                    assertEquals(1, firstEvent.savedCount)
                    assertEquals(3, firstEvent.totalCount)
                    assertEquals(2, firstEvent.failedCount)
                    assertTrue(firstEvent.canRetry)
                    assertEquals("missing.pdf", firstEvent.failures[0].filename)
                    assertEquals(R.string.error_network, firstEvent.failures[0].error.messageRes)
                    assertEquals("disk-full.pdf", firstEvent.failures[1].filename)
                    assertEquals(R.string.error_io, firstEvent.failures[1].error.messageRes)

                    // Retry should request ONLY failed indices [1, 2] without duplicating index 0.
                    failIndex1 = false
                    failIndex2Export = false
                    assertTrue(exporter.retryFailed(key))
                    advanceUntilIdle()

                    val retryEvent = awaitItem()
                    assertEquals(2, retryEvent.savedCount)
                    assertEquals(2, retryEvent.totalCount)
                    assertTrue(retryEvent.failures.isEmpty())
                    assertFalse(retryEvent.canRetry)
                    cancelAndIgnoreRemainingEvents()
                }

                assertEquals(listOf(listOf(0, 1, 2), listOf(1, 2)), requestedIndices)
                assertEquals(
                    listOf("ok.pdf", "disk-full.pdf", "missing.pdf", "disk-full.pdf"),
                    exportedFilenames,
                )
                assertFalse("Retry after full recovery should return false", exporter.retryFailed(key))
            } finally {
                cacheDir.deleteRecursively()
                emlTempRoot.deleteRecursively()
            }
        }

    @Test
    fun topLevelBatchErrorMapsThroughUserFacingErrorMapperAndSupportsRetry() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cacheDir = Files.createTempDirectory("puremail-att-cache").toFile()
            val emlTempRoot = Files.createTempDirectory("puremail-eml-temp").toFile()
            var shouldThrow = true
            val attachments =
                listOf(
                    Attachment(index = 0, filename = "a.pdf", mimeType = "application/pdf", size = 100.0),
                    Attachment(index = 1, filename = "b.pdf", mimeType = "application/pdf", size = 200.0),
                )
            val baseGateway = FakeMailCoreGateway(seedSampleData = false)
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun saveAttachments(
                        emailId: String,
                        indices: List<Int>,
                        directory: String,
                    ): List<SavedAttachmentResult> {
                        if (shouldThrow) {
                            throw MailCoreException.Network("socket timed out")
                        }
                        val dir = File(directory).apply { mkdirs() }
                        return indices.map { idx ->
                            val file = File(dir, "file-$idx.pdf").apply { writeText("ok-$idx") }
                            SavedAttachmentResult(index = idx, path = file.absolutePath)
                        }
                    }
                }
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = testDispatcher,
                )
            val exporter =
                BulkAttachmentExporter(
                    scope = backgroundScope,
                    mailRepository = repo,
                    attachmentsCacheDirProvider = { cacheDir },
                    emlTempRootDirProvider = { emlTempRoot },
                    touchAttachmentFile = {},
                    defaultExportToDownloads = { _, filename, _ -> Result.success(filename) },
                    ioDispatcher = testDispatcher,
                )

            try {
                val key = BulkAttachmentExportKey.Email("email-err")
                exporter.events.test {
                    assertTrue(exporter.exportEmailAttachments("email-err", attachments))
                    advanceUntilIdle()

                    val errEvent = awaitItem()
                    assertEquals(0, errEvent.savedCount)
                    assertEquals(2, errEvent.failedCount)
                    assertEquals("a.pdf", errEvent.firstFailure?.filename)
                    assertEquals(R.string.error_network, errEvent.firstFailure?.error?.messageRes)

                    shouldThrow = false
                    assertTrue(exporter.retryFailed(key))
                    advanceUntilIdle()

                    val okEvent = awaitItem()
                    assertEquals(2, okEvent.savedCount)
                    assertTrue(okEvent.failures.isEmpty())
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                cacheDir.deleteRecursively()
                emlTempRoot.deleteRecursively()
            }
        }
}
