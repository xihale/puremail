package top.xihale.puremail.data.cache

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
}
