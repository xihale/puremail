package top.xihale.puremail.feature.compose

import android.text.format.DateFormat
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
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.FutureDateTimePickerDialogs
import top.xihale.puremail.ui.components.FutureTimeValidationMode
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.icons.CalendarMonth
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.util.LocalizedDateFormatters
import top.xihale.puremail.util.resolveUse24HourClock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class ScheduleSendPreset(
    @param:StringRes val titleRes: Int,
    val formattedTime: String,
    val targetEpochMillis: Long,
)

/**
 * Formats a scheduled delivery epoch timestamp in the user's local timezone and 12h/24h format,
 * e.g. `Dec 25, 8:00 AM` or `Dec 25, 08:00` (or `12月25日 08:00` in Chinese).
 */
fun formatScheduledSendTimestamp(
    epochMillis: Long,
    timeFormat: TimeFormatPreference,
    is24HourSystem: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val use24Hour = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
    return LocalizedDateFormatters.formatMonthDayTime(zoned, use24h = use24Hour, locale = locale)
}

/**
 * Returns the short timezone display abbreviation for the given [zone] at [now], e.g. `PST`.
 */
internal fun formatLocalTimezoneAbbreviation(
    now: ZonedDateTime = ZonedDateTime.now(),
    locale: Locale = Locale.getDefault(),
): String = DateTimeFormatter.ofPattern("zzz", locale).format(now)

/**
 * Builds three context-aware future presets:
 * 1. Tomorrow morning (8:00 AM)
 * 2. Tomorrow afternoon (1:00 PM)
 * 3. Monday morning (8:00 AM on the next Monday strictly after tomorrow so all three are distinct)
 */
internal fun buildScheduleSendPresets(
    now: ZonedDateTime = ZonedDateTime.now(),
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = false,
    locale: Locale = Locale.getDefault(),
): List<ScheduleSendPreset> {
    val zone = now.zone
    val tomorrow = now.toLocalDate().plusDays(1)
    val tomorrowMorning = ZonedDateTime.of(tomorrow, LocalTime.of(8, 0), zone)
    val tomorrowAfternoon = ZonedDateTime.of(tomorrow, LocalTime.of(13, 0), zone)
    val nextMonday = tomorrow.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
    val mondayMorning = ZonedDateTime.of(nextMonday, LocalTime.of(8, 0), zone)

    return listOf(
        ScheduleSendPreset(
            titleRes = R.string.schedule_send_tomorrow_morning,
            formattedTime =
                formatScheduledSendTimestamp(
                    epochMillis = tomorrowMorning.toInstant().toEpochMilli(),
                    timeFormat = timeFormat,
                    is24HourSystem = is24HourSystem,
                    zone = zone,
                    locale = locale,
                ),
            targetEpochMillis = tomorrowMorning.toInstant().toEpochMilli(),
        ),
        ScheduleSendPreset(
            titleRes = R.string.schedule_send_tomorrow_afternoon,
            formattedTime =
                formatScheduledSendTimestamp(
                    epochMillis = tomorrowAfternoon.toInstant().toEpochMilli(),
                    timeFormat = timeFormat,
                    is24HourSystem = is24HourSystem,
                    zone = zone,
                    locale = locale,
                ),
            targetEpochMillis = tomorrowAfternoon.toInstant().toEpochMilli(),
        ),
        ScheduleSendPreset(
            titleRes = R.string.schedule_send_monday_morning,
            formattedTime =
                formatScheduledSendTimestamp(
                    epochMillis = mondayMorning.toInstant().toEpochMilli(),
                    timeFormat = timeFormat,
                    is24HourSystem = is24HourSystem,
                    zone = zone,
                    locale = locale,
                ),
            targetEpochMillis = mondayMorning.toInstant().toEpochMilli(),
        ),
    )
}

/**
 * Computes the default [ZonedDateTime] for the custom time picker given the user's [pickedDate].
 *
 * - If [initialScheduledAt] is provided and falls on [pickedDate] strictly in the future,
 *   its time is preserved (Outbox reschedule flow).
 * - If [pickedDate] is today (relative to [now]), rounds `now + 15 minutes` up to the next
 *   15-minute slot. If no 15-minute slot remains today, rolls both date and time to tomorrow
 *   at 08:00.
 * - Otherwise (a future date), uses [initialScheduledAt]'s local time when provided, or 08:00.
 */
internal fun resolveDefaultScheduleDateTime(
    pickedDate: LocalDate,
    now: ZonedDateTime = ZonedDateTime.now(),
    initialScheduledAt: ZonedDateTime? = null,
): ZonedDateTime {
    val zone = now.zone
    val today = now.toLocalDate()
    val explicitInZone = initialScheduledAt?.withZoneSameInstant(zone)
    if (pickedDate == today) {
        if (explicitInZone != null &&
            explicitInZone.toLocalDate() == today &&
            explicitInZone.isAfter(now)
        ) {
            return explicitInZone.withSecond(0).withNano(0)
        }
        val minTarget = now.plusMinutes(15)
        val hasSubMinute = minTarget.second > 0 || minTarget.nano > 0
        val truncated = minTarget.withSecond(0).withNano(0)
        val effective = if (hasSubMinute) truncated.plusMinutes(1) else truncated
        val remainder = effective.minute % 15
        val rounded =
            if (remainder == 0) {
                effective
            } else {
                effective.plusMinutes((15 - remainder).toLong())
            }
        return if (rounded.toLocalDate() == today) {
            rounded
        } else {
            ZonedDateTime.of(today.plusDays(1), LocalTime.of(8, 0), zone)
        }
    }
    val fallbackTime =
        explicitInZone?.toLocalTime()?.withSecond(0)?.withNano(0)
            ?: LocalTime.of(8, 0)
    return ZonedDateTime.of(pickedDate, fallbackTime, zone)
}

/**
 * Material 3 modal bottom sheet for scheduling or rescheduling an outgoing email,
 * matching the approved Schedule send design mockup.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSendSheet(
    timeFormat: TimeFormatPreference,
    onSelectScheduledAt: (Long) -> Unit,
    onDismiss: () -> Unit,
    isReschedule: Boolean = false,
    initialScheduledAtMillis: Long? = null,
) {
    val context = LocalContext.current
    val is24HourSystem = remember(context) { DateFormat.is24HourFormat(context) }
    val use24Hour =
        remember(timeFormat, is24HourSystem) {
            resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
        }
    val sheetState = rememberStationerySheetState()
    val nowZoned = remember { ZonedDateTime.now() }
    val locale = LocalLocale.current.platformLocale
    val timezoneAbbr = remember(nowZoned, locale) { formatLocalTimezoneAbbreviation(nowZoned, locale = locale) }
    val presets =
        remember(nowZoned, timeFormat, is24HourSystem, locale) {
            buildScheduleSendPresets(
                now = nowZoned,
                timeFormat = timeFormat,
                is24HourSystem = is24HourSystem,
                locale = locale,
            )
        }

    val explicitInitialZoned =
        remember(initialScheduledAtMillis) {
            initialScheduledAtMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
        }
    val initialZoned =
        remember(explicitInitialZoned) {
            explicitInitialZoned
                ?: ZonedDateTime
                    .now()
                    .plusDays(1)
                    .withHour(8)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0)
        }

    var showCustomPicker by remember { mutableStateOf(false) }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        state = sheetState,
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = OpenMailboxSpacing.lg),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 16.dp),
            ) {
                Text(
                    text =
                        stringResource(
                            if (isReschedule) R.string.schedule_send_reschedule_title else R.string.schedule_send_title,
                        ),
                    style =
                        MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.schedule_send_local_time, timezoneAbbr),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            presets.forEach { preset ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                sheetState.hide { onSelectScheduledAt(preset.targetEpochMillis) }
                            }.padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = stringResource(preset.titleRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = preset.formattedTime,
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                fontFeatureSettings = "tnum",
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                thickness = 0.5.dp,
                color = editorialHairlineColor(subtle = true),
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            showCustomPicker = true
                        }.padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CalendarMonth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.schedule_send_pick_date_time),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    if (showCustomPicker) {
        FutureDateTimePickerDialogs(
            initialDate = initialZoned.toLocalDate(),
            initialHour = initialZoned.hour,
            initialMinute = initialZoned.minute,
            is24Hour = use24Hour,
            confirmLabel = stringResource(R.string.schedule_send_confirm),
            pastTimeErrorText = stringResource(R.string.schedule_send_error_past_time),
            validationMode = FutureTimeValidationMode.ON_CONFIRM,
            clampInitialDateToToday = true,
            requireSelectedDateToAdvance = false,
            onDateSelected = { selectedDate ->
                val resolved =
                    resolveDefaultScheduleDateTime(
                        pickedDate = selectedDate,
                        now = ZonedDateTime.now(),
                        initialScheduledAt = explicitInitialZoned,
                    )
                resolved.toLocalDate() to resolved.toLocalTime()
            },
            onConfirm = { targetMillis ->
                showCustomPicker = false
                sheetState.hide { onSelectScheduledAt(targetMillis) }
            },
            onDismiss = { showCustomPicker = false },
        )
    }
}
