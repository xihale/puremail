package top.xihale.puremail.feature.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThreadRowAttachmentFormatTest {

    @Test
    fun formatAttachmentChipDisplay_splitsFilenameAndExtensionCleanly() {
        assertEquals(
            AttachmentChipDisplay(title = "License", typeTag = "DAT"),
            formatAttachmentChipDisplay("License.dat", "application/octet-stream", "Attachment"),
        )
        assertEquals(
            AttachmentChipDisplay(title = "Q3-Roadmap.v2", typeTag = "PDF"),
            formatAttachmentChipDisplay("Q3-Roadmap.v2.pdf", "application/pdf", "Attachment"),
        )
    }

    @Test
    fun formatAttachmentChipDisplay_fallsBackToMimeSubtypeWhenNoExtension() {
        assertEquals(
            AttachmentChipDisplay(title = "invoice", typeTag = "PDF"),
            formatAttachmentChipDisplay("invoice", "application/pdf", "Attachment"),
        )
        assertEquals(
            AttachmentChipDisplay(title = "notes", typeTag = "TXT"),
            formatAttachmentChipDisplay("notes", "text/plain; charset=utf-8", "Attachment"),
        )
        assertEquals(
            AttachmentChipDisplay(title = "Attachment", typeTag = "PNG"),
            formatAttachmentChipDisplay("", "image/png", "Attachment"),
        )
        assertNull(
            formatAttachmentChipDisplay("blob", "application/octet-stream", "Attachment").typeTag,
        )
    }

    @Test
    fun cleanPreviewSnippet_fastPathCollapsesWhitespaceAndInvisibleChars() {
        assertEquals("", cleanPreviewSnippet(null))
        assertEquals("", cleanPreviewSnippet("   \u200B\uFEFF\u00A0  "))
        assertEquals(
            "Hello world <user@example.com>",
            cleanPreviewSnippet("  Hello\u00A0\u200B  world\n\t<user@example.com>  "),
        )
        // Cache hit returns identical result
        assertEquals(
            "Hello world <user@example.com>",
            cleanPreviewSnippet("  Hello\u00A0\u200B  world\n\t<user@example.com>  "),
        )
    }
}
