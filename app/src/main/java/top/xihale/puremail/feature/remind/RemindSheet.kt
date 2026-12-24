package top.xihale.puremail.feature.remind

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.icons.AlarmOff
import top.xihale.puremail.ui.icons.CalendarMonth
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.WbSunny
import top.xihale.puremail.ui.icons.Weekend
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private data class RemindPreset(
    @StringRes val titleRes: Int,
    val subtitle: String,
    val icon: ImageVector,
    val targetEpochMillis: Double,
)

/**
 * Material 3 Expressive modal bottom sheet for scheduling follow-up reminders
 * with quick presets (Later today, Tomorrow, This weekend, Next week) and custom
 * M3 DatePicker / TimePicker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindSheet(
    hasExistingReminder: Boolean,
    onSelectRemindAt: (Double) -> Unit,
    onClearReminder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberStationerySheetState()
    val presets = remember { buildRemindPresets() }

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var pickedDate by remember { mutableStateOf(LocalDate.now().plusDays(1)) }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = sheetState,
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text =
                    stringResource(
                        if (hasExistingReminder) R.string.snoozed_reschedule else R.string.remind_title,
                    ),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

            presets.forEach { preset ->
                RemindOptionRow(
                    icon = preset.icon,
                    title = stringResource(preset.titleRes),
                    subtitle = preset.subtitle,
                    onClick = { sheetState.hide { onSelectRemindAt(preset.targetEpochMillis) } },
                )
            }

            RemindOptionRow(
                icon = Icons.Outlined.CalendarMonth,
                title = stringResource(R.string.remind_pick_date_time),
                subtitle = stringResource(R.string.remind_custom),
                onClick = { showDatePicker = true },
            )

            if (hasExistingReminder) {
                Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                Surface(
                    onClick = { sheetState.hide { onClearReminder() } },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier =
                            Modifier.padding(
                                horizontal = OpenMailboxSpacing.lg,
                                vertical = OpenMailboxSpacing.md,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AlarmOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = stringResource(R.string.snoozed_unsnooze),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val datePickerState =
            rememberDatePickerState(
                initialSelectedDateMillis =
                    pickedDate
                        .atStartOfDay(ZoneId.of("UTC"))
                        .toInstant()
                        .toEpochMilli(),
            )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                Button(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            pickedDate =
                                Instant
                                    .ofEpochMilli(millis)
                                    .atZone(ZoneId.of("UTC"))
                                    .toLocalDate()
                        }
                        showDatePicker = false
                        showTimePicker = true
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.remind_next))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }, shape = CircleShape) {
                    Text(stringResource(R.string.remind_cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
        val timePickerState =
            rememberTimePickerState(
                initialHour = 9,
                initialMinute = 0,
            )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            title = {
                Text(
                    text = stringResource(R.string.remind_select_time),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                TimePicker(state = timePickerState)
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target =
                            ZonedDateTime
                                .of(
                                    pickedDate,
                                    LocalTime.of(timePickerState.hour, timePickerState.minute),
                                    ZoneId.systemDefault(),
                                ).toInstant()
                                .toEpochMilli()
                                .toDouble()
                        showTimePicker = false
                        sheetState.hide { onSelectRemindAt(target) }
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.remind_set))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }, shape = CircleShape) {
                    Text(stringResource(R.string.remind_cancel))
                }
            },
        )
    }
}

@Composable
private fun RemindOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = StationeryInputShape,
        color = thingsSheetItemContainerColor(),
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private class RemindFormatters(
    locale: Locale,
) {
    val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", locale)
    val dayTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, HH:mm", locale)
}

@Volatile
private var cachedRemindLocale: Locale? = null

@Volatile
private var cachedRemindFormatters: RemindFormatters? = null

private fun remindFormattersForDefaultLocale(): RemindFormatters {
    val locale = Locale.getDefault()
    val existing = cachedRemindFormatters
    if (existing != null && cachedRemindLocale == locale) {
        return existing
    }
    return RemindFormatters(locale).also {
        cachedRemindLocale = locale
        cachedRemindFormatters = it
    }
}

private fun buildRemindPresets(): List<RemindPreset> {
    val formatters = remindFormattersForDefaultLocale()
    val timeFormatter = formatters.timeFormatter
    val dayTimeFormatter = formatters.dayTimeFormatter
    val zone = ZoneId.systemDefault()
    val now = ZonedDateTime.now(zone)

    val laterToday =
        if (now.hour < 17) {
            now
                .plusHours(3)
                .withMinute(0)
                .withSecond(0)
                .withNano(0)
        } else {
            now
                .plusDays(1)
                .withHour(9)
                .withMinute(0)
                .withSecond(0)
                .withNano(0)
        }
    val tomorrow =
        now
            .plusDays(1)
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
    val nextWeekend =
        now
            .with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
    val nextWeek =
        now
            .with(TemporalAdjusters.next(DayOfWeek.MONDAY))
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)

    return listOf(
        RemindPreset(
            titleRes = R.string.remind_later_today,
            subtitle = laterToday.format(timeFormatter),
            icon = Icons.Outlined.Schedule,
            targetEpochMillis = laterToday.toInstant().toEpochMilli().toDouble(),
        ),
        RemindPreset(
            titleRes = R.string.remind_tomorrow,
            subtitle = tomorrow.format(dayTimeFormatter),
            icon = Icons.Outlined.WbSunny,
            targetEpochMillis = tomorrow.toInstant().toEpochMilli().toDouble(),
        ),
        RemindPreset(
            titleRes = R.string.remind_this_weekend,
            subtitle = nextWeekend.format(dayTimeFormatter),
            icon = Icons.Outlined.Weekend,
            targetEpochMillis = nextWeekend.toInstant().toEpochMilli().toDouble(),
        ),
        RemindPreset(
            titleRes = R.string.remind_next_week,
            subtitle = nextWeek.format(dayTimeFormatter),
            icon = Icons.Outlined.CalendarMonth,
            targetEpochMillis = nextWeek.toInstant().toEpochMilli().toDouble(),
        ),
    )
}
