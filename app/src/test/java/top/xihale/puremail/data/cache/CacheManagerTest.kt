package top.xihale.puremail.data.cache

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.FileLocalDraftFallbackStore
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.LocalFallbackDraft
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SerializableAttachment
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.compose.ComposeAttachmentStaging
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class CacheManagerTest {
    @Test
    fun `pruneOrphanedComposeStaging preserves stale files referenced by queued LocalFallbackDraft and deletes them after removal`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val tempRoot = Files.createTempDirectory("puremail-cache-manager-test").toFile()
            try {
                val filesDir = File(tempRoot, "files").apply { mkdirs() }
                val fallbackStoreDir = File(tempRoot, "fallback").apply { mkdirs() }
                val stagingRoot = File(filesDir, ComposeAttachmentStaging.DIR_COMPOSE_STAGING).apply { mkdirs() }
                val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }

                val tenDaysAgo = System.currentTimeMillis() - (10L * 24L * 60L * 60L * 1000L)
                val queuedFile =
                    File(pickedDir, "queued-draft-attachment.pdf").apply {
                        writeBytes(ByteArray(256))
                        setLastModified(tenDaysAgo)
                    }
                val orphanFile =
                    File(pickedDir, "true-orphan.pdf").apply {
                        writeBytes(ByteArray(128))
                        setLastModified(tenDaysAgo)
                    }

                // Persist a queued draft to disk using a separate store instance so the repository's store
                // has not loaded it into memory yet (cold background maintenance scenario).
                val writerStore = FileLocalDraftFallbackStore(fallbackStoreDir)
                writerStore.upsert(
                    LocalFallbackDraft(
                        id = "offline-draft-1",
                        accountId = "acc-1",
                        subject = "Offline draft with attachment",
                        body = "Body",
                        attachments =
                            listOf(
                                SerializableAttachment(
                                    path = queuedFile.absolutePath,
                                    filename = "queued-draft-attachment.pdf",
                                    mimeType = "application/pdf",
                                ),
                            ),
                        updatedAtMs = tenDaysAgo,
                    ),
                )

                val repoStore = FileLocalDraftFallbackStore(fallbackStoreDir)
                val settings = InMemorySettingsRepository()
                val repo =
                    MailRepository(
                        gateway = FakeMailCoreGateway(seedSampleData = false),
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        ioDispatcher = testDispatcher,
                        localDraftFallbackStore = repoStore,
                    )

                val fakeContext =
                    object : ContextWrapper(null) {
                        override fun getApplicationContext(): Context = this

                        override fun getFilesDir(): File = filesDir
                    }

                val cacheManager =
                    CacheManager(
                        context = fakeContext,
                        mailRepository = repo,
                        settingsRepository = settings,
                        accountAvatarRepository = null,
                        ioDispatcher = testDispatcher,
                    )

                // First prune: true orphan (>7 days old) is deleted, while queued draft attachment is preserved.
                val firstFreed = cacheManager.pruneOrphanedComposeStaging()
                assertEquals(128L, firstFreed)
                assertFalse(orphanFile.exists())
                assertTrue(queuedFile.exists())

                // Once the queued fallback draft is removed (synced or discarded), pruning deletes the stale file.
                repo.deleteLocalFallbackDraft(localDraftId = "offline-draft-1")
                val secondFreed = cacheManager.pruneOrphanedComposeStaging()
                assertEquals(256L, secondFreed)
                assertFalse(queuedFile.exists())
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    @Test
    fun `touchAttachmentFile dispatches on ioDispatcher and updates file and parent directory timestamps`() =
        runTest {
            val delegateDispatcher = StandardTestDispatcher(testScheduler)
            var ioDispatchCount = 0
            val recordingIoDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        ioDispatchCount += 1
                        delegateDispatcher.dispatch(context, block)
                    }
                }
            val tempRoot = Files.createTempDirectory("puremail-touch-attachment-test").toFile()
            try {
                val cacheDir = File(tempRoot, "cache").apply { mkdirs() }
                val attachmentsDir = File(cacheDir, CacheManager.DIR_ATTACHMENTS).apply { mkdirs() }
                val parentDir = File(attachmentsDir, "email-42-0").apply { mkdirs() }
                val attachmentFile =
                    File(parentDir, "invoice.pdf").apply {
                        writeBytes(ByteArray(64))
                    }
                val staleTimestamp = System.currentTimeMillis() - (2L * 24L * 60L * 60L * 1000L)
                assertTrue(attachmentFile.setLastModified(staleTimestamp))
                assertTrue(parentDir.setLastModified(staleTimestamp))
                val initialFileMtime = attachmentFile.lastModified()
                val initialParentMtime = parentDir.lastModified()

                val settings = InMemorySettingsRepository()
                val repo =
                    MailRepository(
                        gateway = FakeMailCoreGateway(seedSampleData = false),
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        ioDispatcher = delegateDispatcher,
                    )
                val fakeContext =
                    object : ContextWrapper(null) {
                        override fun getApplicationContext(): Context = this

                        override fun getCacheDir(): File = cacheDir
                    }
                val cacheManager =
                    CacheManager(
                        context = fakeContext,
                        mailRepository = repo,
                        settingsRepository = settings,
                        accountAvatarRepository = null,
                        ioDispatcher = recordingIoDispatcher,
                    )

                val job =
                    launch {
                        cacheManager.touchAttachmentFile(attachmentFile.absolutePath)
                    }

                // Nothing has executed yet because the work is scheduled on the injected ioDispatcher.
                assertEquals(initialFileMtime, attachmentFile.lastModified())
                assertEquals(initialParentMtime, parentDir.lastModified())

                advanceUntilIdle()
                assertTrue(job.isCompleted)
                assertTrue("Expected touchAttachmentFile to dispatch on ioDispatcher", ioDispatchCount > 0)
                assertTrue(
                    "Expected attachment file timestamp to advance",
                    attachmentFile.lastModified() > initialFileMtime,
                )
                assertTrue(
                    "Expected parent directory timestamp to advance",
                    parentDir.lastModified() > initialParentMtime,
                )
            } finally {
                tempRoot.deleteRecursively()
            }
        }

    @Test
    fun `touchAttachmentFile leaves parent untouched outside attachmentsCacheDir and ignores missing files`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val tempRoot = Files.createTempDirectory("puremail-touch-outside-test").toFile()
            try {
                val cacheDir = File(tempRoot, "cache").apply { mkdirs() }
                val outsideParent = File(tempRoot, "other").apply { mkdirs() }
                val outsideFile =
                    File(outsideParent, "note.txt").apply {
                        writeText("hello")
                    }
                val staleTimestamp = System.currentTimeMillis() - (2L * 24L * 60L * 60L * 1000L)
                assertTrue(outsideFile.setLastModified(staleTimestamp))
                assertTrue(outsideParent.setLastModified(staleTimestamp))
                val initialFileMtime = outsideFile.lastModified()
                val initialParentMtime = outsideParent.lastModified()

                val settings = InMemorySettingsRepository()
                val repo =
                    MailRepository(
                        gateway = FakeMailCoreGateway(seedSampleData = false),
                        secretStore = InMemorySecretStore(),
                        settingsRepository = settings,
                        undoManager = UndoManager(backgroundScope),
                        scope = backgroundScope,
                        ioDispatcher = testDispatcher,
                    )
                val fakeContext =
                    object : ContextWrapper(null) {
                        override fun getApplicationContext(): Context = this

                        override fun getCacheDir(): File = cacheDir
                    }
                val cacheManager =
                    CacheManager(
                        context = fakeContext,
                        mailRepository = repo,
                        settingsRepository = settings,
                        accountAvatarRepository = null,
                        ioDispatcher = testDispatcher,
                    )

                cacheManager.touchAttachmentFile(outsideFile.absolutePath)
                assertTrue(outsideFile.lastModified() > initialFileMtime)
                assertEquals(initialParentMtime, outsideParent.lastModified())

                // Missing file should be a safe no-op.
                val missingPath = File(cacheDir, "attachments/missing/file.bin").absolutePath
                cacheManager.touchAttachmentFile(missingPath)
                assertFalse(File(missingPath).exists())
            } finally {
                tempRoot.deleteRecursively()
            }
        }
}
