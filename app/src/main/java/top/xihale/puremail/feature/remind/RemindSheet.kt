package top.xihale.puremail.feature.remind

import androidx.annotation.StringRes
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.resolveUse24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.FutureDateTimePickerDialogs
import top.xihale.puremail.ui.components.FutureTimeValidationMode
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationerySheetTitle
import top.xihale.puremail.ui.components.rememberStationerySheetState
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.icons.AlarmOff
import top.xihale.puremail.ui.icons.CalendarMonth
import top.xihale.puremail.ui.icons.CalendarToday
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.WbSunny
import top.xihale.puremail.ui.icons.Weekend
import top.xihale.puremail.util.LocalizedDateFormatters
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class RemindSheetMode {
    SNOOZE,
    FOLLOW_UP,
}

internal data class RemindPreset(
    @StringRes val titleRes: Int,
    val subtitle: String,
    val icon: ImageVector,
    val targetEpochMillis: Double,
)

/**
 * Material 3 Expressive modal bottom sheet for scheduling snooze or follow-up reminders
 * with time-aware quick presets and custom M3 DatePicker / TimePicker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindSheet(
    hasExistingReminder: Boolean,
    timeFormat: TimeFormatPreference,
    is24HourSystem: Boolean,
    onSelectRemindAt: (Double) -> Unit,
    onClearReminder: () -> Unit,
    onDismiss: () -> Unit,
    mode: RemindSheetMode = RemindSheetMode.SNOOZE,
    selectedRemindAtMillis: Long? = null,
) {
    val sheetState = rememberStationerySheetState()
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val locale = LocalLocale.current.platformLocale
    val presets =
        remember(mode, timeFormat, is24HourSystem, locale) {
            when (mode) {
                RemindSheetMode.SNOOZE -> {
                    buildRemindPresets(
                        timeFormat = timeFormat,
                        is24HourSystem = is24HourSystem,
                        locale = locale,
                    )
                }

                RemindSheetMode.FOLLOW_UP -> {
                    buildFollowUpPresets(
                        timeFormat = timeFormat,
                        is24HourSystem = is24HourSystem,
                        locale = locale,
                    )
                }
            }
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
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            StationerySheetTitle(
                title =
                    stringResource(
                        when {
                            mode == RemindSheetMode.FOLLOW_UP -> R.string.follow_up_sheet_title
                            hasExistingReminder -> R.string.snoozed_reschedule
                            else -> R.string.remind_title
                        },
                    ),
            )
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

            presets.forEach { preset ->
                val isSelected =
                    selectedRemindAtMillis != null &&
                        kotlin.math.abs(selectedRemindAtMillis - preset.targetEpochMillis.toLong()) < 60_000L
                RemindOptionRow(
                    icon = preset.icon,
                    title = stringResource(preset.titleRes),
                    subtitle = preset.subtitle,
                    selected = isSelected,
                    onClick = { sheetState.hide { onSelectRemindAt(preset.targetEpochMillis) } },
                )
            }

            RemindOptionRow(
                icon = Icons.Outlined.CalendarMonth,
                title = stringResource(R.string.remind_pick_date_time),
                subtitle = stringResource(R.string.remind_custom),
                selected = false,
                onClick = { showCustomPicker = true },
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
                            text =
                                stringResource(
                                    if (mode == RemindSheetMode.FOLLOW_UP) {
                                        R.string.follow_up_clear
                                    } else {
                                        R.string.snoozed_unsnooze
                                    },
                                ),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }

    if (showCustomPicker) {
        FutureDateTimePickerDialogs(
            initialDate = LocalDate.now().plusDays(1),
            initialHour = 9,
            initialMinute = 0,
            is24Hour = use24h,
            confirmLabel = stringResource(R.string.remind_set),
            pastTimeErrorText = stringResource(R.string.remind_past_time_error),
            validationMode = FutureTimeValidationMode.REACTIVE,
            clampInitialDateToToday = false,
            requireSelectedDateToAdvance = true,
            onConfirm = { targetMillis ->
                showCustomPicker = false
                sheetState.hide { onSelectRemindAt(targetMillis.toDouble()) }
            },
            onDismiss = { showCustomPicker = false },
        )
    }
}

@Composable
internal fun RemindOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = StationeryInputShape,
        color =
            if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
            } else {
                thingsSheetItemContainerColor()
            },
        border = if (selected) null else thingsPaperBorder(),
        shadowElevation = if (selected) 0.dp else thingsPaperShadowElevation(),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { this.selected = selected },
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
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun buildRemindPresets(
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
    now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    locale: Locale = Locale.getDefault(),
): List<RemindPreset> {
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)

    val sameDayPreset =
        when {
            now.hour < 17 -> {
                val laterToday =
                    now
                        .plusHours(3)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0)
                RemindPreset(
                    titleRes = R.string.remind_later_today,
                    subtitle = LocalizedDateFormatters.formatTime(laterToday, use24h = use24h, locale = locale),
                    icon = Icons.Outlined.Schedule,
                    targetEpochMillis = laterToday.toInstant().toEpochMilli().toDouble(),
                )
            }

            now.hour < 21 -> {
                val thisEvening =
                    now
                        .withHour(21)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0)
                RemindPreset(
                    titleRes = R.string.remind_this_evening,
                    subtitle = LocalizedDateFormatters.formatTime(thisEvening, use24h = use24h, locale = locale),
                    icon = Icons.Outlined.Schedule,
                    targetEpochMillis = thisEvening.toInstant().toEpochMilli().toDouble(),
                )
            }

            else -> {
                null
            }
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

    return buildList {
        sameDayPreset?.let(::add)
        add(
            RemindPreset(
                titleRes = R.string.remind_tomorrow,
                subtitle = LocalizedDateFormatters.formatWeekdayTime(tomorrow, use24h = use24h, locale = locale),
                icon = Icons.Outlined.WbSunny,
                targetEpochMillis = tomorrow.toInstant().toEpochMilli().toDouble(),
            ),
        )
        add(
            RemindPreset(
                titleRes = R.string.remind_this_weekend,
                subtitle = LocalizedDateFormatters.formatWeekdayTime(nextWeekend, use24h = use24h, locale = locale),
                icon = Icons.Outlined.Weekend,
                targetEpochMillis = nextWeekend.toInstant().toEpochMilli().toDouble(),
            ),
        )
        add(
            RemindPreset(
                titleRes = R.string.remind_next_week,
                subtitle = LocalizedDateFormatters.formatWeekdayTime(nextWeek, use24h = use24h, locale = locale),
                icon = Icons.Outlined.CalendarMonth,
                targetEpochMillis = nextWeek.toInstant().toEpochMilli().toDouble(),
            ),
        )
    }.distinctBy { it.targetEpochMillis }
}

internal fun buildFollowUpPresets(
    timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    is24HourSystem: Boolean = true,
    now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    locale: Locale = Locale.getDefault(),
): List<RemindPreset> {
    val use24h = resolveUse24HourClock(timeFormat = timeFormat, is24HourSystem = is24HourSystem)
    val tomorrow =
        now
            .plusDays(1)
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
    val inTwoDays =
        now
            .plusDays(2)
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
    val rawNextMonday =
        now
            .with(TemporalAdjusters.next(DayOfWeek.MONDAY))
            .withHour(9)
            .withMinute(0)
            .withSecond(0)
            .withNano(0)
    val nextWeek =
        if (!rawNextMonday.isAfter(inTwoDays)) {
            rawNextMonday.plusWeeks(1)
        } else {
            rawNextMonday
        }

    return listOf(
        RemindPreset(
            titleRes = R.string.remind_tomorrow,
            subtitle = LocalizedDateFormatters.formatWeekdayTime(tomorrow, use24h = use24h, locale = locale),
            icon = Icons.Outlined.WbSunny,
            targetEpochMillis = tomorrow.toInstant().toEpochMilli().toDouble(),
        ),
        RemindPreset(
            titleRes = R.string.follow_up_in_2_days,
            subtitle = LocalizedDateFormatters.formatWeekdayTime(inTwoDays, use24h = use24h, locale = locale),
            icon = Icons.Outlined.Schedule,
            targetEpochMillis = inTwoDays.toInstant().toEpochMilli().toDouble(),
        ),
        RemindPreset(
            titleRes = R.string.remind_next_week,
            subtitle = LocalizedDateFormatters.formatWeekdayTime(nextWeek, use24h = use24h, locale = locale),
            icon = Icons.Outlined.CalendarToday,
            targetEpochMillis = nextWeek.toInstant().toEpochMilli().toDouble(),
        ),
    )
}
