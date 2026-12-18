package top.xihale.puremail.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
 * Material 3 Expressive navigation transitions for PureMail.
 *
 * Uses [MotionScheme] spatial & effects spring specs supplied by the caller (normally
 * `MaterialTheme.motionScheme`), paired within the same fast spatial/effects family.
 * When `reduceMotion` is active, all spatial/scale movement is replaced by a short
 * symmetric fade using [PureMailMotion.ReducedMotionFadeDurationMs].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object NavTransitions {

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
            animationSpec = motionScheme.fastSpatialSpec(),
            initialOffsetX = { fullWidth ->
                (fullWidth * PureMailMotion.SharedAxisXEnterOffsetFraction).toInt()
            },
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun sharedAxisXExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetOffsetX = { fullWidth ->
                -(fullWidth * PureMailMotion.SharedAxisXExitOffsetFraction).toInt()
            },
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun sharedAxisXPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInHorizontally(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialOffsetX = { fullWidth ->
                -(fullWidth * PureMailMotion.SharedAxisXExitOffsetFraction).toInt()
            },
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun sharedAxisXPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetOffsetX = { fullWidth ->
                (fullWidth * PureMailMotion.SharedAxisXEnterOffsetFraction).toInt()
            },
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    // --- Shared Axis Y / Modal Rise (Compose, AttachmentPreview, MessageFile) ---

    fun modalRiseEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInVertically(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialOffsetY = { fullHeight ->
                (fullHeight * PureMailMotion.ModalRiseOffsetFraction).toInt()
            },
        ) + scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = PureMailMotion.FadeThroughScale,
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun modalRisePopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutVertically(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetOffsetY = { fullHeight ->
                (fullHeight * PureMailMotion.ModalRiseOffsetFraction).toInt()
            },
        ) + scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = PureMailMotion.FadeThroughScale,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    /** Source modal exiting forward into another modal destination. */
    fun modalForwardExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    /** Covered background/source screen exiting forward into a modal destination. */
    fun modalBackgroundExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    /** Covered background/source screen re-entering when a modal destination pops. */
    fun modalBackgroundEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = PureMailMotion.ModalBackgroundScale,
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    // --- Fade Through / Shared Axis Z (Search from any source) ---

    fun fadeThroughEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = PureMailMotion.FadeThroughScale,
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = PureMailMotion.FadeThroughScale,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = PureMailMotion.FadeThroughScale,
        ) + fadeIn(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme,
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = PureMailMotion.FadeThroughScale,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }
}
