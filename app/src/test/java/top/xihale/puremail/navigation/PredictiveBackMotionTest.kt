package top.xihale.puremail.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class PredictiveBackMotionTest {
    @Test
    fun underTranslationXIsZeroWhenReduceMotionEnabled() {
        assertEquals(
            0f,
            computePredictiveBackUnderTranslationX(
                backProgress = 0.25f,
                commitProgress = 0f,
                direction = 1f,
                parallaxMaxPx = 54f,
                reduceMotion = true,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            computePredictiveBackUnderTranslationX(
                backProgress = 0.5f,
                commitProgress = 0.4f,
                direction = -1f,
                parallaxMaxPx = 54f,
                reduceMotion = true,
            ),
            0.0001f,
        )
    }

    @Test
    fun underTranslationXAppliesParallaxWhenReduceMotionDisabled() {
        assertEquals(
            -40.5f,
            computePredictiveBackUnderTranslationX(
                backProgress = 0.25f,
                commitProgress = 0f,
                direction = 1f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(
            16.2f,
            computePredictiveBackUnderTranslationX(
                backProgress = 0.5f,
                commitProgress = 0.4f,
                direction = -1f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            ),
            0.0001f,
        )
    }

    @Test
    fun underScrimAlphaIsZeroWhenReduceMotionEnabled() {
        assertEquals(
            0f,
            computePredictiveBackUnderScrimAlpha(
                backProgress = 0.2f,
                commitProgress = 0f,
                reduceMotion = true,
            ),
            0.0001f,
        )
    }

    @Test
    fun underScrimAlphaFollowsRevealProgressWhenReduceMotionDisabled() {
        assertEquals(
            0.192f,
            computePredictiveBackUnderScrimAlpha(
                backProgress = 0.2f,
                commitProgress = 0f,
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            computePredictiveBackUnderScrimAlpha(
                backProgress = 1f,
                commitProgress = 0f,
                reduceMotion = false,
            ),
            0.0001f,
        )
    }
}
