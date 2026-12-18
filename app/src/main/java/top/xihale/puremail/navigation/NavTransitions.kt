package top.xihale.puremail.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Material 3 Expressive & Predictive-Back-safe navigation transitions for PureMail.
 *
 * Screen-level spatial transitions use a critically damped (non-bouncy) spring so
 * predictive-back scrubbing, commit, and cancellation never wobble or overshoot,
 * while effects (alpha) stay paired with `motionScheme.fastEffectsSpec()`.
 *
 * Pop transitions avoid full simultaneous fadeIn/fadeOut ghosting and use full-travel
 * slide/modal dismissal paired with subtle parallax/scale on the revealed screen underneath.
 * When `reduceMotion` is active, all spatial/scale movement is replaced by a short
 * symmetric fade using [PureMailMotion.ReducedMotionFadeDurationMs].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object NavTransitions {

    private fun <T> screenSpatialSpec(): FiniteAnimationSpec<T> =
        spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )

    private fun reducedEnter(): EnterTransition =
        fadeIn(animationSpec = tween(PureMailMotion.ReducedMotionFadeDurationMs))

    private fun reducedExit(): ExitTransition =
        fadeOut(animationSpec = tween(PureMailMotion.ReducedMotionFadeDurationMs))

    // --- Shared Axis X (hierarchical drill-down) ---

    fun sharedAxisXEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInHorizontally(
            animationSpec = screenSpatialSpec(),
            initialOffsetX = { fullWidth -> fullWidth },
        )
    }

    fun sharedAxisXExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = screenSpatialSpec(),
            targetOffsetX = { fullWidth -> -(fullWidth / 4) },
        ) + fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
            targetAlpha = 0.85f,
        )
    }

    fun sharedAxisXPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInHorizontally(
            animationSpec = screenSpatialSpec(),
            initialOffsetX = { fullWidth -> -(fullWidth / 4) },
        ) + scaleIn(
            animationSpec = screenSpatialSpec(),
            initialScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
            initialAlpha = 0.85f,
        )
    }

    fun sharedAxisXPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = screenSpatialSpec(),
            targetOffsetX = { fullWidth -> fullWidth },
        )
    }

    // --- Shared Axis Y / Modal Rise (Compose, AttachmentPreview, MessageFile) ---

    fun modalRiseEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInVertically(
            animationSpec = screenSpatialSpec(),
            initialOffsetY = { fullHeight -> fullHeight },
        )
    }

    fun modalRisePopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutVertically(
            animationSpec = screenSpatialSpec(),
            targetOffsetY = { fullHeight -> fullHeight },
        ) + scaleOut(
            animationSpec = screenSpatialSpec(),
            targetScale = PureMailMotion.FadeThroughScale,
        )
    }

    /** Source modal exiting forward into another modal destination. */
    fun modalForwardExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = screenSpatialSpec(),
            targetScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
            targetAlpha = 0.85f,
        )
    }

    /** Covered background/source screen exiting forward into a modal destination. */
    fun modalBackgroundExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = screenSpatialSpec(),
            targetScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
            targetAlpha = 0.85f,
        )
    }

    /** Covered background/source screen re-entering when a modal destination pops. */
    fun modalBackgroundEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = screenSpatialSpec(),
            initialScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
            initialAlpha = 0.85f,
        )
    }

    // --- Fade Through / Shared Axis Z (Search from any source) ---

    fun fadeThroughEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = screenSpatialSpec(),
            initialScale = PureMailMotion.FadeThroughScale,
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = screenSpatialSpec(),
            initialScale = PureMailMotion.FadeThroughScale,
        ) + fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
            initialAlpha = 0.85f,
        )
    }

    fun fadeThroughPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = screenSpatialSpec(),
            targetScale = 0.92f,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }
}
