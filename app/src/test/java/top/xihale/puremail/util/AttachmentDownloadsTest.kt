package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AttachmentDownloadsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeDownloadFilenameReplacesUnsafeCharactersAndHandlesFallbacks() {
        assertEquals("Q4_report_final_.pdf", sanitizeDownloadFilename("Q4/report:final*.pdf"))
        assertEquals("a_b_c_d_e_f_g_h_i.txt", sanitizeDownloadFilename("a\\b/c:d*e?f\"g<h>i.txt"))
        assertEquals("fallback.bin", sanitizeDownloadFilename("   ", fallbackName = "fallback.bin"))
        assertEquals("attachment", sanitizeDownloadFilename("", fallbackName = "  "))
        assertEquals("attachment", sanitizeDownloadFilename(".."))
        assertEquals("attachment", sanitizeDownloadFilename("."))
    }

    @Test
    fun resolveUniqueTargetFileDeduplicatesNamesWithAndWithoutExtensions() {
        val dir = tempFolder.newFolder("downloads")

        // First file has no conflict.
        val first = resolveUniqueTargetFile(dir, "report.pdf")
        assertEquals("report.pdf", first.name)
        first.writeText("v1")

        // Subsequent conflicts append (1), (2).
        val second = resolveUniqueTargetFile(dir, "report.pdf")
        assertEquals("report (1).pdf", second.name)
        second.writeText("v2")

        val third = resolveUniqueTargetFile(dir, "report.pdf")
        assertEquals("report (2).pdf", third.name)

        // Extensionless file deduplication.
        val noExt1 = resolveUniqueTargetFile(dir, "README")
        assertEquals("README", noExt1.name)
        noExt1.writeText("a")
        val noExt2 = resolveUniqueTargetFile(dir, "README")
        assertEquals("README (1)", noExt2.name)

        // Leading-dot hidden file (dot == 0) is treated as extensionless.
        val hidden1 = resolveUniqueTargetFile(dir, ".env")
        assertEquals(".env", hidden1.name)
        hidden1.writeText("k=v")
        val hidden2 = resolveUniqueTargetFile(dir, ".env")
        assertEquals(".env (1)", hidden2.name)
    }

    @Test
    fun copyAttachmentToDirectorySanitizesDeduplicatesAndCopiesContent() {
        val sourceDir = tempFolder.newFolder("src")
        val destDir = File(tempFolder.root, "nested/downloads")
        val source1 = File(sourceDir, "raw1.bin").apply { writeText("first payload") }
        val source2 = File(sourceDir, "raw2.bin").apply { writeText("second payload") }

        val copied1 = copyAttachmentToDirectory(source1, destDir, "invoice:2026/01.pdf")
        val copied2 = copyAttachmentToDirectory(source2, destDir, "invoice:2026/01.pdf")

        assertEquals("invoice_2026_01.pdf", copied1.name)
        assertEquals("invoice_2026_01 (1).pdf", copied2.name)
        assertEquals("first payload", copied1.readText())
        assertEquals("second payload", copied2.readText())
    }

    @Test
    fun copyAttachmentToDirectoryThrowsWhenSourceMissing() {
        val missing = File(tempFolder.root, "does-not-exist.pdf")
        val destDir = tempFolder.newFolder("dest")
        assertFalse(missing.exists())

        val result = runCatching { copyAttachmentToDirectory(missing, destDir, "doc.pdf") }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }
}
