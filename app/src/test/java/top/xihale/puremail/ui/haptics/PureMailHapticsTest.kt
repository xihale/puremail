package top.xihale.puremail.ui.haptics

import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Test

@SuppressLint("InlinedApi")
class PureMailHapticsTest {
    @Test
    fun `API 34+ uses modern tactile haptic constants`() {
        val api34 = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.CONFIRM, api34),
        )
        assertEquals(
            HapticFeedbackConstants.REJECT,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.REJECT, api34),
        )
        assertEquals(
            HapticFeedbackConstants.SEGMENT_TICK,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.SEGMENT_TICK, api34),
        )
        assertEquals(
            HapticFeedbackConstants.GESTURE_START,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.GESTURE_START, api34),
        )
        assertEquals(
            HapticFeedbackConstants.LONG_PRESS,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.LONG_PRESS, api34),
        )
    }

    @Test
    fun `API 33 falls back cleanly for SEGMENT_TICK while keeping API 30+ constants`() {
        val api33 = Build.VERSION_CODES.TIRAMISU
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.SEGMENT_TICK, api33),
        )
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.CONFIRM, api33),
        )
        assertEquals(
            HapticFeedbackConstants.GESTURE_START,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.GESTURE_START, api33),
        )
    }

    @Test
    fun `API 29 falls back cleanly to pre-R haptic constants`() {
        val api29 = Build.VERSION_CODES.Q
        assertEquals(
            HapticFeedbackConstants.CONTEXT_CLICK,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.CONFIRM, api29),
        )
        assertEquals(
            HapticFeedbackConstants.LONG_PRESS,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.REJECT, api29),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.SEGMENT_TICK, api29),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            PureMailHaptics.resolveHapticConstant(PureMailHapticType.GESTURE_START, api29),
        )
    }
}
