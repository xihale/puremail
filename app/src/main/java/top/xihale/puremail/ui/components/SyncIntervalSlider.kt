package top.xihale.puremail.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.icons.WarningAmber
import top.xihale.puremail.ui.motion.PureMailMotion
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Battery impact level for a configured background refresh interval.
 */
enum class SyncBatteryWarning {
    NONE,
    MODERATE,
    HIGH,
}

/**
 * Discrete stepped options for background auto-refresh interval.
 *
 * The 9 stops place the 5 labeled anchors (`1m`, `5m`, `15m`, `30m`, `1h`) at even indices
 * (`0, 2, 4, 6, 8`) so every label sits directly beneath its corresponding tick mark.
 */
object SyncIntervalOptions {
    val VALUES_MINUTES: List<Int> = listOf(1, 3, 5, 10, 15, 20, 30, 45, 60)
    val LABELED_INDICES: List<Int> = listOf(0, 2, 4, 6, 8)

    const val MIN_MINUTES = 1
    const val MAX_MINUTES = 60
    const val HIGH_BATTERY_THRESHOLD_MINUTES = 5
    const val BATTERY_WARNING_THRESHOLD_MINUTES = 15

    fun indexOfMinutes(minutes: Int): Int {
        val clamped = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)
        return VALUES_MINUTES.indices.minByOrNull { abs(VALUES_MINUTES[it] - clamped) } ?: 0
    }

    fun minutesAtIndex(index: Int): Int = VALUES_MINUTES[index.coerceIn(0, VALUES_MINUTES.lastIndex)]

    fun batteryWarningLevel(minutes: Int): SyncBatteryWarning =
        when {
            minutes <= HIGH_BATTERY_THRESHOLD_MINUTES -> SyncBatteryWarning.HIGH
            minutes < BATTERY_WARNING_THRESHOLD_MINUTES -> SyncBatteryWarning.MODERATE
            else -> SyncBatteryWarning.NONE
        }
}

/**
 * Material 3 Expressive stepped slider for choosing the background auto-refresh interval
 * (minimum 1 minute, maximum 1 hour) with an inline battery-drain warning for short intervals.
 */
@Composable
fun SyncIntervalSlider(
    selectedMinutes: Int,
    onMinutesChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onMinutesChangeFinished: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val selectedIndex = SyncIntervalOptions.indexOfMinutes(selectedMinutes)
    val snappedMinutes = SyncIntervalOptions.minutesAtIndex(selectedIndex)
    val warning = SyncIntervalOptions.batteryWarningLevel(snappedMinutes)
    val sliderState =
        rememberSliderState(
            value = selectedIndex.toFloat(),
            steps = SyncIntervalOptions.VALUES_MINUTES.size - 2,
            trackRange = 0f..SyncIntervalOptions.VALUES_MINUTES.lastIndex.toFloat(),
        )
    LaunchedEffect(selectedIndex) {
        val target = selectedIndex.toFloat()
        if (sliderState.value != target) {
            sliderState.value = target
        }
    }

    val accentColor =
        when (warning) {
            SyncBatteryWarning.HIGH -> scheme.error
            SyncBatteryWarning.MODERATE -> thingsTodayYellowColor()
            SyncBatteryWarning.NONE -> scheme.primary
        }
    val accentTextColor =
        when (warning) {
            SyncBatteryWarning.HIGH -> scheme.error
            SyncBatteryWarning.MODERATE -> thingsTodayYellowTextColor()
            SyncBatteryWarning.NONE -> scheme.primary
        }
    val activeTickColor =
        when (warning) {
            SyncBatteryWarning.HIGH -> scheme.onError.copy(alpha = 0.65f)
            SyncBatteryWarning.MODERATE -> scheme.surface.copy(alpha = 0.7f)
            SyncBatteryWarning.NONE -> scheme.onPrimary.copy(alpha = 0.65f)
        }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.sync_interval_label),
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.4f),
            )
            Text(
                text = syncIntervalDisplayLabel(snappedMinutes),
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = if (enabled) accentTextColor else scheme.onSurfaceVariant.copy(alpha = 0.4f),
            )
        }

        Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

        Slider(
            state = sliderState,
            onValueChange = { raw ->
                val nextIndex = raw.roundToInt().coerceIn(0, SyncIntervalOptions.VALUES_MINUTES.lastIndex)
                val nextMinutes = SyncIntervalOptions.minutesAtIndex(nextIndex)
                if (nextMinutes != snappedMinutes) {
                    onMinutesChange(nextMinutes)
                }
            },
            onValueChangeFinished = onMinutesChangeFinished,
            enabled = enabled,
            colors =
                SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                    activeTickColor = activeTickColor,
                    inactiveTrackColor = scheme.surfaceContainerHighest,
                    inactiveTickColor = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                ),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SyncIntervalOptions.LABELED_INDICES.forEach { stopIndex ->
                val stopMinutes = SyncIntervalOptions.minutesAtIndex(stopIndex)
                val isCurrent = stopIndex == selectedIndex
                Text(
                    text = syncIntervalShortLabel(stopMinutes),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    color =
                        when {
                            !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.35f)
                            isCurrent -> accentTextColor
                            else -> scheme.onSurfaceVariant
                        },
                )
            }
        }

        AnimatedVisibility(
            visible = enabled && warning != SyncBatteryWarning.NONE,
            enter = PureMailMotion.expandEnter(),
            exit = PureMailMotion.shrinkExit(),
        ) {
            val containerColor =
                when (warning) {
                    SyncBatteryWarning.HIGH -> scheme.errorContainer
                    SyncBatteryWarning.MODERATE -> thingsTodayYellowContainerColor()
                    SyncBatteryWarning.NONE -> scheme.surfaceContainer
                }
            val contentColor =
                when (warning) {
                    SyncBatteryWarning.HIGH -> scheme.onErrorContainer
                    SyncBatteryWarning.MODERATE -> scheme.onSurface
                    SyncBatteryWarning.NONE -> scheme.onSurfaceVariant
                }
            val iconTint =
                when (warning) {
                    SyncBatteryWarning.HIGH -> scheme.error
                    SyncBatteryWarning.MODERATE -> thingsOnTodayYellowContainerColor()
                    SyncBatteryWarning.NONE -> scheme.onSurfaceVariant
                }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = containerColor,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = OpenMailboxSpacing.md)
                        .politeLiveRegion(mergeDescendants = true),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = iconTint,
                        modifier =
                            Modifier
                                .padding(top = 1.dp)
                                .size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text =
                            stringResource(
                                if (warning == SyncBatteryWarning.HIGH) {
                                    R.string.sync_interval_warning_high
                                } else {
                                    R.string.sync_interval_warning_moderate
                                },
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                    )
                }
            }
        }
    }
}

@Composable
fun syncIntervalDisplayLabel(minutes: Int): String =
    if (minutes >= 60 && minutes % 60 == 0) {
        stringResource(R.string.sync_interval_value_hour, minutes / 60)
    } else {
        stringResource(R.string.sync_interval_value_min, minutes)
    }

@Composable
private fun syncIntervalShortLabel(minutes: Int): String =
    if (minutes >= 60 && minutes % 60 == 0) {
        stringResource(R.string.sync_interval_short_hour, minutes / 60)
    } else {
        stringResource(R.string.sync_interval_short_min, minutes)
    }
