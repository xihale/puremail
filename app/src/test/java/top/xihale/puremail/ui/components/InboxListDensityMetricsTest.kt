package top.xihale.puremail.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.theme.OpenMailboxSpacing

class InboxListDensityMetricsTest {
    @Test
    fun `resolves distinct spacing, avatar size, and chip visibility per density`() {
        val compact = resolveInboxListDensityMetrics(InboxDensity.COMPACT, previewLines = 1)
        val default = resolveInboxListDensityMetrics(InboxDensity.DEFAULT, previewLines = 2)
        val comfortable = resolveInboxListDensityMetrics(InboxDensity.COMFORTABLE, previewLines = 3)

        assertEquals(OpenMailboxSpacing.sm, compact.verticalPadding)
        assertEquals(OpenMailboxSpacing.md, default.verticalPadding)
        assertEquals(OpenMailboxSpacing.lg, comfortable.verticalPadding)

        assertEquals(32.dp, compact.avatarSize)
        assertEquals(40.dp, default.avatarSize)
        assertEquals(40.dp, comfortable.avatarSize)

        assertFalse(compact.showAttachmentChips)
        assertTrue(default.showAttachmentChips)
        assertTrue(comfortable.showAttachmentChips)

        assertTrue(compact.minRowHeight >= 48.dp)
        assertTrue(default.minRowHeight >= compact.minRowHeight)
        assertTrue(comfortable.minRowHeight >= default.minRowHeight)
    }

    @Test
    fun `clamps previewLines and updates showPreview flag`() {
        val off = resolveInboxListDensityMetrics(InboxDensity.COMPACT, previewLines = 0)
        assertEquals(0, off.previewLines)
        assertFalse(off.showPreview)

        val negative = resolveInboxListDensityMetrics(InboxDensity.DEFAULT, previewLines = -5)
        assertEquals(0, negative.previewLines)
        assertFalse(negative.showPreview)

        val overflow = resolveInboxListDensityMetrics(InboxDensity.COMFORTABLE, previewLines = 10)
        assertEquals(3, overflow.previewLines)
        assertTrue(overflow.showPreview)
    }
}
