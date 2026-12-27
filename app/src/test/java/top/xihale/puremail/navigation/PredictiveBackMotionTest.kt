package top.xihale.puremail.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictiveBackMotionTest {
    private val defaultMetrics =
        TransitionMotionMetrics(
            cornerMaxPx = 84f,
            shadowMaxPx = 54f,
            edgeGapPx = 24f,
            maxYShiftPx = 72f,
            parallaxMaxPx = 54f,
        )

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

    @Test
    fun predictiveBackOverTransformAppliesScaleShiftVerticalClampAndCorners() {
        val transform =
            computePredictiveBackOverTransform(
                backProgress = 0.5f,
                commitProgress = 0f,
                isPredictiveCommitting = false,
                direction = 1f,
                containerWidthPx = 1000f,
                startTouchY = 100f,
                currentTouchY = 2600f,
                metrics = defaultMetrics,
                reduceMotion = false,
            )

        assertEquals(0.95f, transform.scaleX, 0.0001f)
        assertEquals(0.95f, transform.scaleY, 0.0001f)
        // maxHorizontalShift = (1000 / 20) - 24 = 26; dragX = 1 * 26 * 0.5 = 13
        assertEquals(13f, transform.translationX, 0.0001f)
        // rawY = 2500 / 20 = 125 -> clamped to 72; 72 * 0.5 = 36
        assertEquals(36f, transform.translationY, 0.0001f)
        assertEquals(1f, transform.alpha, 0.0001f)
        assertEquals(27f, transform.shadowElevation, 0.0001f)
        assertEquals(42f, transform.cornerRadiusPx, 0.0001f)
        assertTrue(transform.clip)
    }

    @Test
    fun predictiveBackOverTransformClampsHorizontalShiftWhenWidthIsZeroOrNarrow() {
        val zeroWidth =
            computePredictiveBackOverTransform(
                backProgress = 0.5f,
                commitProgress = 0f,
                isPredictiveCommitting = false,
                direction = 1f,
                containerWidthPx = 0f,
                startTouchY = 0f,
                currentTouchY = 0f,
                metrics = defaultMetrics,
                reduceMotion = false,
            )
        assertEquals(0f, zeroWidth.translationX, 0.0001f)

        val tinyCorner =
            computePredictiveBackOverTransform(
                backProgress = 0.005f,
                commitProgress = 0f,
                isPredictiveCommitting = false,
                direction = -1f,
                containerWidthPx = 300f,
                startTouchY = 0f,
                currentTouchY = 0f,
                metrics = defaultMetrics,
                reduceMotion = false,
            )
        assertEquals(0f, tinyCorner.translationX, 0.0001f)
        assertEquals(0.42f, tinyCorner.cornerRadiusPx, 0.0001f)
        assertFalse(tinyCorner.clip)
    }

    @Test
    fun predictiveBackOverTransformFadesAndShiftsOnCommit() {
        val committing =
            computePredictiveBackOverTransform(
                backProgress = 0.5f,
                commitProgress = 0.4f,
                isPredictiveCommitting = true,
                direction = -1f,
                containerWidthPx = 1000f,
                startTouchY = 200f,
                currentTouchY = 0f,
                metrics = defaultMetrics,
                reduceMotion = false,
            )

        // dragScale = 0.95, commitScale = 0.976 -> 0.9272
        assertEquals(0.9272f, committing.scaleX, 0.0001f)
        assertEquals(0.9272f, committing.scaleY, 0.0001f)
        // dragX = -1 * 26 * 0.5 = -13; commitX = -1 * 180 * 0.4 = -72 -> -85
        assertEquals(-85f, committing.translationX, 0.0001f)
        // rawY = -200 / 20 = -10; -10 * 0.5 = -5
        assertEquals(-5f, committing.translationY, 0.0001f)
        assertEquals(0.6f, committing.alpha, 0.0001f)
        assertEquals(27f, committing.shadowElevation, 0.0001f)
        assertTrue(committing.clip)
    }

    @Test
    fun predictiveBackOverTransformRespectsReduceMotionWhileFadingOnCommit() {
        val dragging =
            computePredictiveBackOverTransform(
                backProgress = 0.6f,
                commitProgress = 0f,
                isPredictiveCommitting = false,
                direction = 1f,
                containerWidthPx = 1000f,
                startTouchY = 0f,
                currentTouchY = 500f,
                metrics = defaultMetrics,
                reduceMotion = true,
            )
        assertEquals(TransitionLayerTransform.Identity, dragging)

        val committing =
            computePredictiveBackOverTransform(
                backProgress = 0.6f,
                commitProgress = 0.75f,
                isPredictiveCommitting = true,
                direction = 1f,
                containerWidthPx = 1000f,
                startTouchY = 0f,
                currentTouchY = 500f,
                metrics = defaultMetrics,
                reduceMotion = true,
            )
        assertEquals(1f, committing.scaleX, 0.0001f)
        assertEquals(1f, committing.scaleY, 0.0001f)
        assertEquals(0f, committing.translationX, 0.0001f)
        assertEquals(0f, committing.translationY, 0.0001f)
        assertEquals(0.25f, committing.alpha, 0.0001f)
        assertEquals(0f, committing.shadowElevation, 0.0001f)
        assertEquals(0f, committing.cornerRadiusPx, 0.0001f)
        assertFalse(committing.clip)
    }

    @Test
    fun stackTransitionTransformSlidesOverAndParallaxesUnderForPushAndPop() {
        val pushOver =
            computeStackTransitionTransform(
                progress = 0.25f,
                isPush = true,
                isUnder = false,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            )
        assertEquals(750f, pushOver.translationX, 0.0001f)
        assertEquals(1f, pushOver.alpha, 0.0001f)
        assertEquals(1f, pushOver.scaleX, 0.0001f)
        assertFalse(pushOver.clip)

        val pushUnder =
            computeStackTransitionTransform(
                progress = 0.25f,
                isPush = true,
                isUnder = true,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            )
        // slideFraction = 0.75 -> -54 * 1.4 * 0.25 = -18.9
        assertEquals(-18.9f, pushUnder.translationX, 0.0001f)
        assertEquals(1f, pushUnder.alpha, 0.0001f)

        val popOver =
            computeStackTransitionTransform(
                progress = 0.4f,
                isPush = false,
                isUnder = false,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            )
        assertEquals(400f, popOver.translationX, 0.0001f)
        assertEquals(1f, popOver.alpha, 0.0001f)

        val popUnder =
            computeStackTransitionTransform(
                progress = 0.4f,
                isPush = false,
                isUnder = true,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = false,
            )
        // slideFraction = 0.4 -> -54 * 1.4 * 0.6 = -45.36
        assertEquals(-45.36f, popUnder.translationX, 0.0001f)
        assertEquals(1f, popUnder.alpha, 0.0001f)
    }

    @Test
    fun stackTransitionTransformCrossfadesWithoutSlideWhenReduceMotionEnabled() {
        val pushOver =
            computeStackTransitionTransform(
                progress = 0.3f,
                isPush = true,
                isUnder = false,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = true,
            )
        assertEquals(0f, pushOver.translationX, 0.0001f)
        assertEquals(0.3f, pushOver.alpha, 0.0001f)

        val popOver =
            computeStackTransitionTransform(
                progress = 0.3f,
                isPush = false,
                isUnder = false,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = true,
            )
        assertEquals(0f, popOver.translationX, 0.0001f)
        assertEquals(0.7f, popOver.alpha, 0.0001f)

        val under =
            computeStackTransitionTransform(
                progress = 0.3f,
                isPush = true,
                isUnder = true,
                containerWidthPx = 1000f,
                parallaxMaxPx = 54f,
                reduceMotion = true,
            )
        assertEquals(TransitionLayerTransform.Identity, under)
    }

    @Test
    fun transitionLayerTransformResetsToIdentityWhenIdle() {
        val idle =
            computeTransitionLayerTransform(
                isUnder = false,
                predictiveActive = false,
                isPredictiveCommitting = false,
                hasActiveTransition = false,
                isPushTransition = false,
                backProgress = 0.8f,
                commitProgress = 0.5f,
                transitionProgress = 0.5f,
                direction = 1f,
                containerWidthPx = 1000f,
                startTouchY = 0f,
                currentTouchY = 400f,
                metrics = defaultMetrics,
                reduceMotion = false,
            )
        assertEquals(TransitionLayerTransform.Identity, idle)
        assertEquals(1f, idle.scaleX, 0.0001f)
        assertEquals(1f, idle.scaleY, 0.0001f)
        assertEquals(0f, idle.translationX, 0.0001f)
        assertEquals(0f, idle.translationY, 0.0001f)
        assertEquals(1f, idle.alpha, 0.0001f)
        assertEquals(0f, idle.shadowElevation, 0.0001f)
        assertEquals(0f, idle.cornerRadiusPx, 0.0001f)
        assertFalse(idle.clip)
    }

    @Test
    fun underEntryScrimAlphaCoversPredictivePushPopReduceMotionAndIdle() {
        var backReads = 0
        var commitReads = 0
        var transitionReads = 0

        // Predictive back reads only backProgress and commitProgress
        assertEquals(
            0.192f,
            computeUnderEntryScrimAlpha(
                predictiveActive = true,
                hasActiveTransition = true,
                isPushTransition = false,
                backProgress = {
                    backReads++
                    0.2f
                },
                commitProgress = {
                    commitReads++
                    0f
                },
                transitionProgress = {
                    transitionReads++
                    0.5f
                },
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(1, backReads)
        assertEquals(1, commitReads)
        assertEquals(0, transitionReads)

        // Push transition: slideFraction = 1 - 0.75 = 0.25 -> 0.16 * 0.75 = 0.12
        backReads = 0
        commitReads = 0
        transitionReads = 0
        assertEquals(
            0.12f,
            computeUnderEntryScrimAlpha(
                predictiveActive = false,
                hasActiveTransition = true,
                isPushTransition = true,
                backProgress = {
                    backReads++
                    0f
                },
                commitProgress = {
                    commitReads++
                    0f
                },
                transitionProgress = {
                    transitionReads++
                    0.75f
                },
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(0, backReads)
        assertEquals(0, commitReads)
        assertEquals(1, transitionReads)

        // Pop transition: slideFraction = 0.25 -> 0.16 * 0.75 = 0.12
        backReads = 0
        commitReads = 0
        transitionReads = 0
        assertEquals(
            0.12f,
            computeUnderEntryScrimAlpha(
                predictiveActive = false,
                hasActiveTransition = true,
                isPushTransition = false,
                backProgress = {
                    backReads++
                    0f
                },
                commitProgress = {
                    commitReads++
                    0f
                },
                transitionProgress = {
                    transitionReads++
                    0.25f
                },
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(0, backReads)
        assertEquals(0, commitReads)
        assertEquals(1, transitionReads)

        // Reduce motion suppresses transition scrim and still skips inactive providers
        backReads = 0
        commitReads = 0
        transitionReads = 0
        assertEquals(
            0f,
            computeUnderEntryScrimAlpha(
                predictiveActive = false,
                hasActiveTransition = true,
                isPushTransition = true,
                backProgress = {
                    backReads++
                    0f
                },
                commitProgress = {
                    commitReads++
                    0f
                },
                transitionProgress = {
                    transitionReads++
                    0.5f
                },
                reduceMotion = true,
            ),
            0.0001f,
        )
        assertEquals(0, backReads)
        assertEquals(0, commitReads)
        assertEquals(1, transitionReads)

        // Idle returns 0 without reading any progress provider
        backReads = 0
        commitReads = 0
        transitionReads = 0
        assertEquals(
            0f,
            computeUnderEntryScrimAlpha(
                predictiveActive = false,
                hasActiveTransition = false,
                isPushTransition = false,
                backProgress = {
                    backReads++
                    0.5f
                },
                commitProgress = {
                    commitReads++
                    0f
                },
                transitionProgress = {
                    transitionReads++
                    0.5f
                },
                reduceMotion = false,
            ),
            0.0001f,
        )
        assertEquals(0, backReads)
        assertEquals(0, commitReads)
        assertEquals(0, transitionReads)
    }
}
