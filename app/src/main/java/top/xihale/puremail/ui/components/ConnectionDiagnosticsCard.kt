package top.xihale.puremail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.ConnectionStageStatus
import top.xihale.puremail.feature.accounts.ConnectionDiagnosticsUi
import top.xihale.puremail.feature.accounts.DiagnosticRowTone
import top.xihale.puremail.feature.accounts.DiagnosticStageRowUi
import top.xihale.puremail.feature.accounts.LocalizedText
import top.xihale.puremail.ui.icons.ErrorOutline

@Composable
fun ConnectionDiagnosticsCard(
    diagnostics: ConnectionDiagnosticsUi,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    Surface(
        shape = StationeryTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            DiagnosticStageRow(row = diagnostics.imap)
            DiagnosticStageRow(row = diagnostics.smtp)
        }
    }
}

@Composable
internal fun DiagnosticStageRow(row: DiagnosticStageRowUi) {
    val containerColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiaryContainer
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.errorContainer
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainer
        }
    val iconWellColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
        }
    val accentColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val titleColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.tertiary
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.error
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
        }
    val detailColor =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
            DiagnosticRowTone.FAILED -> MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.88f)
            DiagnosticRowTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val icon =
        when (row.tone) {
            DiagnosticRowTone.VERIFIED -> Icons.Rounded.CheckCircle
            DiagnosticRowTone.FAILED -> Icons.Rounded.ErrorOutline
            DiagnosticRowTone.NEUTRAL -> Icons.Rounded.Info
        }

    val title = resolveLocalizedText(row.titleText)
    val detail =
        if (row.status == ConnectionStageStatus.FAILED && row.hintText != null) {
            val hint = resolveLocalizedText(row.hintText)
            stringResource(R.string.account_diag_detail_failed, row.host, row.port, hint)
        } else {
            resolveLocalizedText(row.detailText)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(StationeryIconBadgeShape)
                .background(containerColor)
                .politeLiveRegion(mergeDescendants = true)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(top = 1.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(iconWellColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = titleColor,
            )
            Text(
                text = detail,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                color = detailColor,
            )
        }
    }
}

@Composable
private fun resolveLocalizedText(text: LocalizedText): String =
    if (text.args.isEmpty()) {
        stringResource(text.resId)
    } else {
        stringResource(text.resId, *text.args.toTypedArray())
    }
