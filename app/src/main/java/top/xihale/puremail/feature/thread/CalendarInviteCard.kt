package top.xihale.puremail.feature.thread

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.CalendarToday
import top.xihale.puremail.ui.icons.EventAvailable
import top.xihale.puremail.ui.icons.PersonOutline
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Tactile Things 3 Paper-on-Tray calendar invite card parsed from an iCalendar (`.ics`) payload.
 * Displays event metadata (title, time range, location, organizer), RSVP pill buttons with
 * in-flight SMTP sending feedback, and a secondary one-tap Add to Calendar action.
 */
@Composable
fun CalendarInviteCard(
    icsContent: String,
    modifier: Modifier = Modifier,
    selectedAnswer: String? = null,
    onAnswer: (String) -> Unit = {},
    sendingAnswer: String? = null,
    showRsvpActions: Boolean = true,
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    onAddToCalendar: (ParsedCalendarEvent) -> Unit = {},
) {
    val defaultSummary = stringResource(R.string.thread_calendar_invitation)
    val is24HourSystem = LocalIs24HourClock.current
    val locale = LocalLocale.current.platformLocale
    val event =
        remember(icsContent, defaultSummary, timeFormat, is24HourSystem, locale) {
            parseCalendarEvent(
                ics = icsContent,
                defaultSummary = defaultSummary,
                displayLocale = locale,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
            )
        }
    val isSending = sendingAnswer != null
    val rsvpEnabled = event.canReply && !isSending

    Surface(
        shape = StationeryInputShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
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

            Column(
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                if (!event.startLabel.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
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
                            modifier = Modifier.size(18.dp),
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

                val organizerDisplay = event.organizerDisplay
                if (!organizerDisplay.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PersonOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.thread_invite_organizer, organizerDisplay),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (showRsvpActions) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    InviteAnswerButton(
                        label = stringResource(R.string.thread_invite_accept),
                        value = "ACCEPTED",
                        selectedAnswer = selectedAnswer,
                        sendingAnswer = sendingAnswer,
                        enabled = rsvpEnabled,
                        onClick = { onAnswer("ACCEPTED") },
                        modifier = Modifier.weight(1f),
                    )
                    InviteAnswerButton(
                        label = stringResource(R.string.thread_invite_maybe),
                        value = "TENTATIVE",
                        selectedAnswer = selectedAnswer,
                        sendingAnswer = sendingAnswer,
                        enabled = rsvpEnabled,
                        onClick = { onAnswer("TENTATIVE") },
                        modifier = Modifier.weight(1f),
                    )
                    InviteAnswerButton(
                        label = stringResource(R.string.thread_invite_decline),
                        value = "DECLINED",
                        selectedAnswer = selectedAnswer,
                        sendingAnswer = sendingAnswer,
                        enabled = rsvpEnabled,
                        onClick = { onAnswer("DECLINED") },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (!event.canReply) {
                    Text(
                        text = stringResource(R.string.thread_invite_missing_organizer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FilledTonalButton(
                onClick = { onAddToCalendar(event) },
                shape = CircleShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.EventAvailable,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text(
                    text = stringResource(R.string.thread_invite_add_to_calendar),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
    sendingAnswer: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSendingThis = sendingAnswer == value
    val isSelected = selectedAnswer == value
    val isHighlighted = isSelected || isSendingThis
    val containerColor by animateColorAsState(
        targetValue =
            if (isHighlighted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "invite_answer_container",
    )
    val contentColor by animateColorAsState(
        targetValue =
            if (isHighlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "invite_answer_content",
    )
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = containerColor,
                contentColor = contentColor,
                disabledContainerColor =
                    if (isSendingThis) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
                    },
                disabledContentColor =
                    if (isSendingThis) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
            ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        if (isSendingThis) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.thread_invite_sending),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
