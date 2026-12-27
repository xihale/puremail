package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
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
import androidx.compose.ui.res.stringResource
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

enum class FutureTimeValidationMode {
    REACTIVE,
    ON_CONFIRM,
}

private fun LocalDate.toUtcStartOfDayMillis(): Long =
    atStartOfDay(ZoneId.of("UTC"))
        .toInstant()
        .toEpochMilli()

@OptIn(ExperimentalMaterial3Api::class)
internal fun createFutureSelectableDates(today: LocalDate = LocalDate.now()): SelectableDates {
    val todayStartUtcMillis = today.toUtcStartOfDayMillis()
    return object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis >= todayStartUtcMillis

        override fun isSelectableYear(year: Int): Boolean = year >= today.year
    }
}

/**
 * Validates that a local [date] + [hour]:[minute] in [zone] is strictly after [nowMillis].
 * Returns the epoch millis if valid, or `null` if the timestamp is in the past or present.
 */
internal fun resolveFutureDateTimeMillis(
    date: LocalDate,
    hour: Int,
    minute: Int,
    zone: ZoneId = ZoneId.systemDefault(),
    nowMillis: Long = System.currentTimeMillis(),
): Long? {
    val candidate =
        ZonedDateTime
            .of(date, LocalTime.of(hour, minute), zone)
            .toInstant()
            .toEpochMilli()
    return candidate.takeIf { it > nowMillis }
}

/**
 * Shared two-step Material 3 date and time picker dialog flow enforcing future date/time selection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FutureDateTimePickerDialogs(
    initialDate: LocalDate,
    initialHour: Int,
    initialMinute: Int,
    is24Hour: Boolean,
    confirmLabel: String,
    pastTimeErrorText: String,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
    validationMode: FutureTimeValidationMode = FutureTimeValidationMode.REACTIVE,
    clampInitialDateToToday: Boolean = false,
    requireSelectedDateToAdvance: Boolean = true,
    onDateSelected: ((LocalDate) -> Pair<LocalDate, LocalTime>)? = null,
) {
    var showTimePicker by remember { mutableStateOf(false) }
    var pickedDate by remember { mutableStateOf(initialDate) }
    var pickedTime by remember { mutableStateOf(LocalTime.of(initialHour, initialMinute)) }
    var pastTimeError by remember { mutableStateOf(false) }

    if (!showTimePicker) {
        val today = remember { LocalDate.now() }
        val todayStartUtcMillis = remember(today) { today.toUtcStartOfDayMillis() }
        val selectableDates = remember(today) { createFutureSelectableDates(today) }
        val rawInitialMillis = pickedDate.toUtcStartOfDayMillis()
        val initialSelectedDateMillis =
            if (clampInitialDateToToday) {
                rawInitialMillis.coerceAtLeast(todayStartUtcMillis)
            } else {
                rawInitialMillis
            }
        val datePickerState =
            rememberDatePickerState(
                initialSelectedDateMillis = initialSelectedDateMillis,
                selectableDates = selectableDates,
            )
        val datePickerColors =
            DatePickerDefaults.colors(
                containerColor = thingsDialogContainerColor(),
            )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            colors = datePickerColors,
            confirmButton = {
                Button(
                    enabled = !requireSelectedDateToAdvance || datePickerState.selectedDateMillis != null,
                    onClick = {
                        val selectedDate =
                            datePickerState.selectedDateMillis?.let { millis ->
                                Instant
                                    .ofEpochMilli(millis)
                                    .atZone(ZoneId.of("UTC"))
                                    .toLocalDate()
                            } ?: pickedDate
                        val (resolvedDate, resolvedTime) =
                            onDateSelected?.invoke(selectedDate)
                                ?: (selectedDate to LocalTime.of(initialHour, initialMinute))
                        pickedDate = resolvedDate
                        pickedTime = resolvedTime
                        pastTimeError = false
                        showTimePicker = true
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.remind_next))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss, shape = CircleShape) {
                    Text(stringResource(R.string.remind_cancel))
                }
            },
        ) {
            DatePicker(
                state = datePickerState,
                colors = datePickerColors,
            )
        }
    } else {
        val timePickerState =
            rememberTimePickerState(
                initialHour = pickedTime.hour,
                initialMinute = pickedTime.minute,
                is24Hour = is24Hour,
            )
        val isTimeInFuture =
            if (validationMode == FutureTimeValidationMode.REACTIVE) {
                resolveFutureDateTimeMillis(
                    date = pickedDate,
                    hour = timePickerState.hour,
                    minute = timePickerState.minute,
                ) != null
            } else {
                true
            }
        val showPastTimeError =
            if (validationMode == FutureTimeValidationMode.REACTIVE) {
                !isTimeInFuture
            } else {
                pastTimeError
            }
        StationeryDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.remind_select_time),
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    TimePicker(state = timePickerState)
                    if (showPastTimeError) {
                        Text(
                            text = pastTimeErrorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmEnabled = if (validationMode == FutureTimeValidationMode.REACTIVE) isTimeInFuture else true,
            onConfirm = {
                val validTarget =
                    resolveFutureDateTimeMillis(
                        date = pickedDate,
                        hour = timePickerState.hour,
                        minute = timePickerState.minute,
                    )
                if (validTarget != null) {
                    pastTimeError = false
                    onConfirm(validTarget)
                } else if (validationMode == FutureTimeValidationMode.ON_CONFIRM) {
                    pastTimeError = true
                }
            },
            confirmContent = {
                Text(confirmLabel)
            },
            onDismiss = onDismiss,
            dismissContent = {
                Text(stringResource(R.string.remind_cancel))
            },
        )
    }
}
