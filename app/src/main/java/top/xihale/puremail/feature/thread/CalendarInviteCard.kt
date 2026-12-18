package top.xihale.puremail.feature.thread

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.motion.PureMailMotion
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class ParsedCalendarEvent(
    val summary: String,
    val startLabel: String?,
    val location: String?,
    val organizer: String?,
)

/**
 * Compact M3 Expressive calendar invite card parsed from an iCalendar (`.ics`) payload,
 * offering Accept / Maybe / Decline tonal pill buttons.
 */
@Composable
fun CalendarInviteCard(
    icsContent: String,
    selectedAnswer: String?,
    onAnswer: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultSummary = stringResource(R.string.thread_calendar_invitation)
    val event = remember(icsContent, defaultSummary) {
        parseCalendarEvent(icsContent, defaultSummary = defaultSummary)
    }

    Surface(
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CalendarToday,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = event.summary,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!event.startLabel.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = event.startLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!event.location.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = event.location,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                InviteAnswerButton(
                    label = stringResource(R.string.thread_invite_accept),
                    value = "ACCEPTED",
                    selectedAnswer = selectedAnswer,
                    onClick = { onAnswer("ACCEPTED") },
                    modifier = Modifier.weight(1f),
                )
                InviteAnswerButton(
                    label = stringResource(R.string.thread_invite_maybe),
                    value = "TENTATIVE",
                    selectedAnswer = selectedAnswer,
                    onClick = { onAnswer("TENTATIVE") },
                    modifier = Modifier.weight(1f),
                )
                InviteAnswerButton(
                    label = stringResource(R.string.thread_invite_decline),
                    value = "DECLINED",
                    selectedAnswer = selectedAnswer,
                    onClick = { onAnswer("DECLINED") },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun InviteAnswerButton(
    label: String,
    value: String,
    selectedAnswer: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSelected = selectedAnswer == value
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "invite_answer_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "invite_answer_content",
    )
    FilledTonalButton(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        modifier = modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

internal fun parseCalendarEvent(
    ics: String,
    defaultSummary: String = "Calendar Invitation",
): ParsedCalendarEvent {
    val lines = ics.replace("\r\n", "\n").lines()
    var summary: String? = null
    var dtStart: String? = null
    var location: String? = null
    var organizer: String? = null

    for (raw in lines) {
        val line = raw.trim()
        when {
            line.startsWith("SUMMARY", ignoreCase = true) && summary == null -> {
                summary = line.substringAfter(":", "").trim().ifBlank { null }
            }
            line.startsWith("DTSTART", ignoreCase = true) && dtStart == null -> {
                dtStart = formatIcsDate(line.substringAfter(":", "").trim())
            }
            line.startsWith("LOCATION", ignoreCase = true) && location == null -> {
                location = line.substringAfter(":", "").trim().ifBlank { null }
            }
            line.startsWith("ORGANIZER", ignoreCase = true) && organizer == null -> {
                organizer = line.substringAfter(":", "").removePrefix("mailto:").trim().ifBlank { null }
            }
        }
    }

    return ParsedCalendarEvent(
        summary = summary ?: defaultSummary,
        startLabel = dtStart,
        location = location,
        organizer = organizer,
    )
}

private val ICS_UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
private val ICS_LOCAL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

@Volatile
private var cachedIcsLocale: Locale? = null

@Volatile
private var cachedIcsDisplayFormatter: DateTimeFormatter? = null

private fun icsDisplayFormatter(): DateTimeFormatter {
    val locale = Locale.getDefault()
    val existing = cachedIcsDisplayFormatter
    if (existing != null && cachedIcsLocale == locale) {
        return existing
    }
    return DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm", locale).also {
        cachedIcsLocale = locale
        cachedIcsDisplayFormatter = it
    }
}

private fun formatIcsDate(raw: String): String? {
    if (raw.isBlank()) return null
    val cleaned = raw.trim()
    return runCatching {
        val zdt = when {
            cleaned.endsWith("Z") && cleaned.length >= 16 -> {
                LocalDateTime.parse(cleaned.take(16), ICS_UTC_FORMATTER).atZone(ZoneOffset.UTC)
            }
            cleaned.contains("T") && cleaned.length >= 15 -> {
                LocalDateTime.parse(cleaned.take(15), ICS_LOCAL_FORMATTER).atZone(ZoneOffset.systemDefault())
            }
            else -> return cleaned
        }
        zdt.withZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(icsDisplayFormatter())
    }.getOrDefault(cleaned)
}
