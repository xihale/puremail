package top.xihale.puremail.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.feature.inbox.attachmentIconFor
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.icons.Compress
import top.xihale.puremail.ui.icons.ContentCopy
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.DriveFileMove
import top.xihale.puremail.ui.icons.OpenInNew

@Immutable
internal data class InspectedRecipient(
    val field: RecipientField,
    val address: Address,
)

@Immutable
internal data class InspectedAttachment(
    val attachment: OutgoingAttachment,
    val sizeBytes: Long?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecipientDetailSheet(
    recipient: InspectedRecipient,
    onCopyAddress: (String) -> Unit,
    onMoveToField: (RecipientField) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberStationerySheetState()
    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = sheetState,
    ) { dismiss ->
        RecipientDetailSheetContent(
            recipient = recipient,
            onCopyAddress = {
                dismiss {
                    onDismiss()
                    onCopyAddress(recipient.address.email)
                }
            },
            onMoveToField = { targetField ->
                dismiss {
                    onDismiss()
                    onMoveToField(targetField)
                }
            },
            onRemove = {
                dismiss {
                    onDismiss()
                    onRemove()
                }
            },
        )
    }
}

@Composable
internal fun RecipientDetailSheetContent(
    recipient: InspectedRecipient,
    onCopyAddress: () -> Unit,
    onMoveToField: (RecipientField) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayName =
        recipient.address.name
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val targetFields =
        remember(recipient.field) {
            RecipientField.entries.filter { it != recipient.field }
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = OpenMailboxSpacing.xl),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = OpenMailboxSpacing.lg),
        ) {
            Text(
                text = displayName ?: recipient.address.email,
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (displayName != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = recipient.address.email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            SheetActionRow(
                label = stringResource(R.string.compose_recipient_copy_address),
                icon = Icons.Rounded.ContentCopy,
                onClick = onCopyAddress,
            )
            targetFields.forEach { targetField ->
                val fieldLabel =
                    when (targetField) {
                        RecipientField.TO -> stringResource(R.string.compose_field_to)
                        RecipientField.CC -> stringResource(R.string.compose_field_cc)
                        RecipientField.BCC -> stringResource(R.string.compose_field_bcc)
                    }
                SheetActionRow(
                    label = stringResource(R.string.compose_recipient_move_to, fieldLabel),
                    icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                    onClick = { onMoveToField(targetField) },
                )
            }
            SheetActionRow(
                label = stringResource(R.string.compose_recipient_remove_action),
                icon = Icons.Rounded.DeleteOutline,
                onClick = onRemove,
                isDestructive = true,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachmentDetailSheet(
    inspected: InspectedAttachment,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    imageSizePreset: ComposeImageSizePreset? = null,
    onOpenImageSize: (() -> Unit)? = null,
) {
    val sheetState = rememberStationerySheetState()
    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = sheetState,
    ) { dismiss ->
        AttachmentDetailSheetContent(
            inspected = inspected,
            imageSizePreset = imageSizePreset,
            onOpenImageSize =
                onOpenImageSize?.let { openImageSize ->
                    {
                        dismiss {
                            onDismiss()
                            openImageSize()
                        }
                    }
                },
            onPreview = {
                dismiss {
                    onDismiss()
                    onPreview()
                }
            },
            onRemove = {
                dismiss {
                    onDismiss()
                    onRemove()
                }
            },
        )
    }
}

@Composable
internal fun AttachmentDetailSheetContent(
    inspected: InspectedAttachment,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    imageSizePreset: ComposeImageSizePreset? = null,
    onOpenImageSize: (() -> Unit)? = null,
) {
    val attachment = inspected.attachment
    val icon =
        remember(attachment.filename, attachment.mimeType) {
            attachmentIconFor(attachment.filename, attachment.mimeType)
        }
    val formattedSize =
        remember(inspected.sizeBytes) {
            inspected.sizeBytes?.takeIf { it >= 0L }?.let { formatFileSize(it.toDouble()) }
        }
    val mimeLabel =
        attachment.mimeType.trim().ifEmpty {
            stringResource(R.string.compose_attachment_unknown_type)
        }
    val metadataLine =
        if (formattedSize != null) {
            "$mimeLabel · $formattedSize"
        } else {
            mimeLabel
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = OpenMailboxSpacing.xl),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = OpenMailboxSpacing.lg),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Surface(
                shape = StationeryIconBadgeShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = attachment.filename.ifBlank { stringResource(R.string.inbox_attachment_badge) },
                    style =
                        MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = metadataLine,
                    style =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontFeatureSettings = "tnum",
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            if (onOpenImageSize != null && imageSizePreset != null) {
                val presetLabel = composeImageSizePresetLabel(imageSizePreset)
                SheetActionRow(
                    label = stringResource(R.string.compose_attachment_image_size_action, presetLabel),
                    icon = Icons.Rounded.Compress,
                    onClick = onOpenImageSize,
                )
            }
            SheetActionRow(
                label = stringResource(R.string.compose_attachment_preview_action),
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                onClick = onPreview,
            )
            SheetActionRow(
                label = stringResource(R.string.compose_attachment_remove_action),
                icon = Icons.Rounded.DeleteOutline,
                onClick = onRemove,
                isDestructive = true,
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = false,
) {
    val containerColor: Color =
        if (isDestructive) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        } else {
            thingsSheetItemContainerColor()
        }
    val contentColor: Color =
        if (isDestructive) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val iconTint: Color =
        if (isDestructive) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val border: BorderStroke? = if (isDestructive) null else thingsPaperBorder()
    val elevation = if (isDestructive) 0.dp else thingsPaperShadowElevation()

    Surface(
        onClick = onClick,
        shape = StationeryInputShape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        shadowElevation = elevation,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                color = contentColor,
            )
        }
    }
}
