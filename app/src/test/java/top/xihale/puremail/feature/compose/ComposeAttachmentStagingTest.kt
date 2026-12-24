package top.xihale.puremail.feature.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory

class ComposeAttachmentStagingTest {
    @Test
    fun `pruneOrphanedStagingFiles deletes stale orphans while preserving active and recent files`() {
        val stagingRoot = createTempDirectory("compose-staging-test").toFile()
        val sessionId = "session-${UUID.randomUUID()}"
        try {
            val pickedDir = File(stagingRoot, ComposeAttachmentStaging.SUBDIR_PICKED).apply { mkdirs() }
            val draftDir = File(stagingRoot, "${ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS}/draft-1").apply { mkdirs() }

            val staleOrphan =
                File(pickedDir, "orphan.pdf").apply {
                    writeBytes(ByteArray(128))
                    setLastModified(1_000L)
                }
            val staleActive =
                File(pickedDir, "active.pdf").apply {
                    writeBytes(ByteArray(256))
                    setLastModified(1_000L)
                }
            val recentOrphan =
                File(draftDir, "recent.png").apply {
                    writeBytes(ByteArray(64))
                    setLastModified(10_000L)
                }

            ComposeAttachmentStaging.updateActivePaths(sessionId, listOf(staleActive.absolutePath))

            val freed =
                ComposeAttachmentStaging.pruneOrphanedStagingFiles(
                    stagingRoot = stagingRoot,
                    cutoffMillis = 5_000L,
                )

            assertEquals(128L, freed)
            assertFalse(staleOrphan.exists())
            assertTrue(staleActive.exists())
            assertTrue(recentOrphan.exists())
            assertTrue(stagingRoot.exists())
        } finally {
            ComposeAttachmentStaging.clearActivePaths(sessionId)
            stagingRoot.deleteRecursively()
        }
    }

    @Test
    fun `deleteManagedFiles deletes only files under stagingRoot and removes empty subdirectories`() {
        val stagingRoot = createTempDirectory("compose-staging-delete").toFile()
        val outsideRoot = createTempDirectory("compose-outside").toFile()
        try {
            val draftDir = File(stagingRoot, "${ComposeAttachmentStaging.SUBDIR_DRAFT_ATTACHMENTS}/42").apply { mkdirs() }
            val managedFile = File(draftDir, "managed.pdf").apply { writeBytes(ByteArray(100)) }
            val outsideFile = File(outsideRoot, "external.pdf").apply { writeBytes(ByteArray(100)) }

            val freed =
                ComposeAttachmentStaging.deleteManagedFiles(
                    paths = listOf(managedFile.absolutePath, outsideFile.absolutePath),
                    stagingRoot = stagingRoot,
                )

            assertEquals(100L, freed)
            assertFalse(managedFile.exists())
            assertFalse(draftDir.exists())
            assertTrue(stagingRoot.exists())
            assertTrue(outsideFile.exists())
        } finally {
            stagingRoot.deleteRecursively()
            outsideRoot.deleteRecursively()
        }
    }
}
