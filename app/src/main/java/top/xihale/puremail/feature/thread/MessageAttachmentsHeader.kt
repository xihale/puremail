package top.xihale.puremail.feature.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.icons.Download

@Composable
internal fun MessageAttachmentsHeader(
    attachments: List<Attachment>,
    isSavingAll: Boolean,
    onSaveAll: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
) {
    val reduceMotion = LocalReduceMotion.current
    val totalSize = attachments.sumOf { it.size.coerceAtLeast(0.0) }
    val summaryText =
        pluralStringResource(
            id = R.plurals.thread_attachments_header_summary,
            count = attachments.size,
            attachments.size,
            formatFileSize(totalSize),
        )
    val savingDescription = stringResource(R.string.attach_saving_to_downloads)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding),
    ) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = editorialHairlineColor(subtle = true),
            modifier = Modifier.padding(top = OpenMailboxSpacing.sm),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = OpenMailboxSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                enabled = !isSavingAll,
                onClick = onSaveAll,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                colors =
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
            ) {
                if (isSavingAll) {
                    if (reduceMotion) {
                        CircularProgressIndicator(
                            progress = { 0.65f },
                            modifier =
                                Modifier
                                    .size(16.dp)
                                    .semantics { contentDescription = savingDescription },
                            strokeWidth = 2.dp,
                            strokeCap = StrokeCap.Round,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier =
                                Modifier
                                    .size(16.dp)
                                    .semantics { contentDescription = savingDescription },
                            strokeWidth = 2.dp,
                            strokeCap = StrokeCap.Round,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text =
                        stringResource(
                            if (isSavingAll) R.string.attach_saving_all else R.string.attach_save_all,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
    }
}
