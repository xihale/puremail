package top.xihale.puremail.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor

@Composable
internal fun composeImageSizePresetLabel(preset: ComposeImageSizePreset): String =
    when (preset) {
        ComposeImageSizePreset.ACTUAL -> stringResource(R.string.compose_image_size_preset_actual)
        ComposeImageSizePreset.LARGE -> stringResource(R.string.compose_image_size_preset_large)
        ComposeImageSizePreset.MEDIUM -> stringResource(R.string.compose_image_size_preset_medium)
        ComposeImageSizePreset.SMALL -> stringResource(R.string.compose_image_size_preset_small)
    }

@Composable
private fun composeImageSizePresetDescription(
    preset: ComposeImageSizePreset,
    isRecommended: Boolean,
): String {
    val base =
        when (preset) {
            ComposeImageSizePreset.ACTUAL -> stringResource(R.string.compose_image_size_desc_actual)
            ComposeImageSizePreset.LARGE -> stringResource(R.string.compose_image_size_desc_large)
            ComposeImageSizePreset.MEDIUM -> stringResource(R.string.compose_image_size_desc_medium)
            ComposeImageSizePreset.SMALL -> stringResource(R.string.compose_image_size_desc_small)
        }
    return if (isRecommended) {
        stringResource(R.string.compose_image_size_desc_recommended, base)
    } else {
        base
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeImageSizeSheet(
    sheetState: ComposeImageSizeSheetState,
    onSelectPreset: (ComposeImageSizePreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val modalSheetState = rememberStationerySheetState()
    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = modalSheetState,
    ) { dismiss ->
        ComposeImageSizeSheetContent(
            sheetState = sheetState,
            onSelectPreset = { preset ->
                dismiss {
                    onSelectPreset(preset)
                }
            },
            onDismiss = {
                dismiss {
                    onDismiss()
                }
            },
        )
    }
}

@Composable
internal fun ComposeImageSizeSheetContent(
    sheetState: ComposeImageSizeSheetState,
    onSelectPreset: (ComposeImageSizePreset) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit = {},
) {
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
            val title =
                if (sheetState.isOverLimitRecovery) {
                    pluralStringResource(
                        id = R.plurals.compose_image_size_recovery_title,
                        count = sheetState.photoCount,
                    )
                } else {
                    stringResource(R.string.compose_image_size_sheet_title)
                }
            val subtitle =
                if (sheetState.isOverLimitRecovery) {
                    pluralStringResource(
                        id = R.plurals.compose_image_size_recovery_subtitle,
                        count = sheetState.photoCount,
                    )
                } else {
                    pluralStringResource(
                        id = R.plurals.compose_image_size_sheet_subtitle,
                        count = sheetState.photoCount,
                        sheetState.photoCount,
                    )
                }
            Text(
                text = title,
                style =
                    MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sheetState.isComputing) {
                Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.75.dp,
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        strokeCap = StrokeCap.Round,
                    )
                    Text(
                        text = stringResource(R.string.compose_image_size_calculating),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            sheetState.options.forEach { option ->
                val isSelected = option.preset == sheetState.selectedPreset && !option.isOverLimit
                val isRecommended = option.preset == sheetState.recommendedPreset && !option.isOverLimit
                ComposeImageSizeOptionRow(
                    option = option,
                    isSelected = isSelected,
                    isRecommended = isRecommended,
                    onClick = { onSelectPreset(option.preset) },
                )
            }
        }

        if (sheetState.isOverLimitRecovery) {
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(
                    onClick = onDismiss,
                ) {
                    Text(
                        text =
                            pluralStringResource(
                                id = R.plurals.compose_image_size_skip_photo,
                                count = sheetState.photoCount,
                            ),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposeImageSizeOptionRow(
    option: ComposeImageSizeOption,
    isSelected: Boolean,
    isRecommended: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = composeImageSizePresetLabel(option.preset)
    val description = composeImageSizePresetDescription(option.preset, isRecommended)
    val formattedSize =
        remember(option.totalAttachmentBytes, option.isEstimated) {
            val formatted = formatFileSize(option.totalAttachmentBytes.toDouble())
            if (option.isEstimated) "~$formatted" else formatted
        }

    val isDisabled = option.isOverLimit
    val containerColor =
        when {
            isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            isDisabled -> thingsSheetItemContainerColor().copy(alpha = 0.55f)
            else -> thingsSheetItemContainerColor()
        }
    val titleColor =
        when {
            isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
            isDisabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            else -> MaterialTheme.colorScheme.onSurface
        }
    val subtitleColor =
        when {
            isSelected -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
            isDisabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val border =
        when {
            isSelected -> null
            isDisabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            else -> thingsPaperBorder()
        }
    val elevation = if (isSelected || isDisabled) 0.dp else thingsPaperShadowElevation()

    Surface(
        onClick = onClick,
        enabled = !option.isOverLimit,
        shape = StationeryInputShape,
        color = containerColor,
        contentColor = titleColor,
        border = border,
        shadowElevation = elevation,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics {
                    role = Role.RadioButton
                    selected = isSelected
                },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = titleColor,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                )
            }

            if (option.isOverLimit) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formattedSize,
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color = titleColor,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.compose_image_size_over_limit),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Text(
                        text = formattedSize,
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color = titleColor,
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
