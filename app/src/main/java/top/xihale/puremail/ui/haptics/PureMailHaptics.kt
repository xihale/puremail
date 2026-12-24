package top.xihale.puremail.ui.haptics

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

internal enum class PureMailHapticType {
    CONFIRM,
    REJECT,
    SEGMENT_TICK,
    GESTURE_START,
    LONG_PRESS,
}

/**
 * Tactile haptic feedback helper using Android 14+ (API 34+) [HapticFeedbackConstants]
 * (`CONFIRM`, `REJECT`, `SEGMENT_TICK`, `GESTURE_START`) with crisp `<34` / `<30` fallbacks.
 *
 * Always respects the user's [enabled] (`hapticsEnabled`) preference.
 */
@Immutable
class PureMailHaptics internal constructor(
    private val view: View,
    private val enabled: Boolean,
) {
    fun confirm() = perform(PureMailHapticType.CONFIRM)

    fun reject() = perform(PureMailHapticType.REJECT)

    fun segmentTick() = perform(PureMailHapticType.SEGMENT_TICK)

    fun gestureStart() = perform(PureMailHapticType.GESTURE_START)

    fun longPress() = perform(PureMailHapticType.LONG_PRESS)

    private fun perform(type: PureMailHapticType) {
        if (!enabled) return
        view.performHapticFeedback(resolveHapticConstant(type, Build.VERSION.SDK_INT))
    }

    internal companion object {
        fun resolveHapticConstant(
            type: PureMailHapticType,
            sdkInt: Int,
        ): Int =
            when (type) {
                PureMailHapticType.CONFIRM -> {
                    if (sdkInt >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.CONTEXT_CLICK
                    }
                }

                PureMailHapticType.REJECT -> {
                    if (sdkInt >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.REJECT
                    } else {
                        HapticFeedbackConstants.LONG_PRESS
                    }
                }

                PureMailHapticType.SEGMENT_TICK -> {
                    if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        HapticFeedbackConstants.SEGMENT_TICK
                    } else {
                        HapticFeedbackConstants.CLOCK_TICK
                    }
                }

                PureMailHapticType.GESTURE_START -> {
                    if (sdkInt >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.GESTURE_START
                    } else {
                        HapticFeedbackConstants.CLOCK_TICK
                    }
                }

                PureMailHapticType.LONG_PRESS -> {
                    HapticFeedbackConstants.LONG_PRESS
                }
            }
    }
}

@Composable
fun rememberPureMailHaptics(enabled: Boolean): PureMailHaptics {
    val view = LocalView.current
    return remember(view, enabled) {
        PureMailHaptics(view = view, enabled = enabled)
    }
}
