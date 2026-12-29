package top.xihale.puremail.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxSpacing

/**
 * Shared layout metrics derived from [InboxDensity] and preview line preferences so the
 * primary inbox list, live Appearance preview, Search results, Burst Digest rows, and Snoozed
 * cards stay visually aligned.
 */
@Immutable
data class InboxListDensityMetrics(
    val density: InboxDensity,
    val previewLines: Int,
    val verticalPadding: Dp,
    val compactBottomPadding: Dp,
    val avatarSize: Dp,
    val selectionCheckSize: Dp,
    val minRowHeight: Dp,
    val showAttachmentChips: Boolean,
) {
    val showPreview: Boolean
        get() = previewLines > 0
}

fun resolveInboxListDensityMetrics(
    density: InboxDensity,
    previewLines: Int,
): InboxListDensityMetrics {
    val clampedPreviewLines = SettingsRepository.clampPreviewLines(previewLines)
    return when (density) {
        InboxDensity.COMFORTABLE -> {
            InboxListDensityMetrics(
                density = density,
                previewLines = clampedPreviewLines,
                verticalPadding = OpenMailboxSpacing.lg,
                compactBottomPadding = OpenMailboxSpacing.sm,
                avatarSize = 40.dp,
                selectionCheckSize = 22.dp,
                minRowHeight = 72.dp,
                showAttachmentChips = true,
            )
        }

        InboxDensity.DEFAULT -> {
            InboxListDensityMetrics(
                density = density,
                previewLines = clampedPreviewLines,
                verticalPadding = OpenMailboxSpacing.md,
                compactBottomPadding = OpenMailboxSpacing.xs,
                avatarSize = 40.dp,
                selectionCheckSize = 22.dp,
                minRowHeight = 64.dp,
                showAttachmentChips = true,
            )
        }

        InboxDensity.COMPACT -> {
            InboxListDensityMetrics(
                density = density,
                previewLines = clampedPreviewLines,
                verticalPadding = OpenMailboxSpacing.sm,
                compactBottomPadding = OpenMailboxSpacing.xs,
                avatarSize = 32.dp,
                selectionCheckSize = 18.dp,
                minRowHeight = 48.dp,
                showAttachmentChips = false,
            )
        }
    }
}
