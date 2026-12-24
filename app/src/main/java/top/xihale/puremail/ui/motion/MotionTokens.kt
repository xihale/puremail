package top.xihale.puremail.ui.motion

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import top.xihale.puremail.theme.LocalReduceMotion

/**
 * Shared Phase 2a core motion tokens and reduced-motion helpers for PureMail.
 *
 * Components should prefer the [Composable] spec helpers below over reading
 * [MaterialTheme.motionScheme] directly so they automatically honor both the
 * in-app `reduceMotion` setting and the system "Remove animations" setting.
 */
@Suppress("ktlint:standard:property-naming")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object PureMailMotion {
    const val SharedAxisXEnterOffsetFraction = 0.16f
    const val SharedAxisXExitOffsetFraction = 0.06f
    const val ModalRiseOffsetFraction = 0.10f
    const val FadeThroughScale = 0.96f
    const val ModalBackgroundScale = 0.96f
    const val ReducedMotionFadeDurationMs = 120

    /**
     * Motion scheme whose spatial and effects specs all snap instantly, so Material 3
     * components stop bouncing/sliding when reduced motion is enabled.
     */
    val ReducedMotionScheme: MotionScheme =
        object : MotionScheme {
            override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()

            override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()

            override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()

            override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()

            override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()

            override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
        }

    @Composable
    fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.fastSpatialSpec()

    @Composable
    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.defaultSpatialSpec()

    @Composable
    fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.slowSpatialSpec()

    @Composable
    fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.fastEffectsSpec()

    @Composable
    fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.defaultEffectsSpec()

    @Composable
    fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else MaterialTheme.motionScheme.slowEffectsSpec()

    /**
     * Critically damped (non-bouncy) spatial spring for height/clip expansions and
     * directional rotations where overshoot would visibly clip or wobble.
     */
    @Composable
    fun <T> noBounceSpatialSpec(): FiniteAnimationSpec<T> =
        if (LocalReduceMotion.current) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
        }

    @Composable
    fun expandEnter(): EnterTransition =
        if (LocalReduceMotion.current) {
            fadeIn(snap())
        } else {
            expandVertically(noBounceSpatialSpec()) + fadeIn(fastEffectsSpec())
        }

    @Composable
    fun shrinkExit(): ExitTransition =
        if (LocalReduceMotion.current) {
            fadeOut(snap())
        } else {
            shrinkVertically(noBounceSpatialSpec()) + fadeOut(fastEffectsSpec())
        }

    @Composable
    fun fadeEnter(): EnterTransition = fadeIn(fastEffectsSpec())

    @Composable
    fun fadeExit(): ExitTransition = fadeOut(fastEffectsSpec())
}
