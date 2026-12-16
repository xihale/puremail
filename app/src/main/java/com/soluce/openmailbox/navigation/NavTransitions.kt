package com.soluce.openmailbox.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme

/**
 * Material 3 Expressive navigation transitions for OpenMailbox.
 *
 * Uses [MotionScheme.expressive] spatial & effects spring specs when motion is enabled,
 * and falls back to fast fade-only transitions when `reduceMotion` is active.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object NavTransitions {

    private const val REDUCED_ENTER_MS = 150
    private const val REDUCED_EXIT_MS = 120

    private fun reducedEnter(): EnterTransition = fadeIn(animationSpec = tween(REDUCED_ENTER_MS))
    private fun reducedExit(): ExitTransition = fadeOut(animationSpec = tween(REDUCED_EXIT_MS))

    // --- Shared Axis X (hierarchical drill-down: Mailbox -> Thread/Settings, Settings -> Sub-screens) ---

    fun sharedAxisXEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInHorizontally(
            animationSpec = motionScheme.defaultSpatialSpec(),
            initialOffsetX = { fullWidth -> (fullWidth * 0.22f).toInt() },
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    fun sharedAxisXExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = motionScheme.defaultSpatialSpec(),
            targetOffsetX = { fullWidth -> -(fullWidth * 0.08f).toInt() },
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun sharedAxisXPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInHorizontally(
            animationSpec = motionScheme.defaultSpatialSpec(),
            initialOffsetX = { fullWidth -> -(fullWidth * 0.08f).toInt() },
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    fun sharedAxisXPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutHorizontally(
            animationSpec = motionScheme.defaultSpatialSpec(),
            targetOffsetX = { fullWidth -> (fullWidth * 0.22f).toInt() },
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    // --- Shared Axis Y / Modal Rise (Compose) ---

    fun modalRiseEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return slideInVertically(
            animationSpec = motionScheme.defaultSpatialSpec(),
            initialOffsetY = { fullHeight -> (fullHeight * 0.14f).toInt() },
        ) + scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = 0.96f,
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    fun modalRisePopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return slideOutVertically(
            animationSpec = motionScheme.defaultSpatialSpec(),
            targetOffsetY = { fullHeight -> (fullHeight * 0.14f).toInt() },
        ) + scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = 0.96f,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun modalRiseBackgroundExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = 0.98f,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun modalRiseBackgroundPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = 0.98f,
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    // --- Fade Through / Shared Axis Z (Mailbox <-> Search) ---

    fun fadeThroughEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = 0.94f,
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    fun fadeThroughExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = 0.96f,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }

    fun fadeThroughPopEnter(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): EnterTransition {
        if (reduceMotion) return reducedEnter()
        return scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
            initialScale = 0.96f,
        ) + fadeIn(animationSpec = motionScheme.defaultEffectsSpec())
    }

    fun fadeThroughPopExit(
        reduceMotion: Boolean,
        motionScheme: MotionScheme = MotionScheme.expressive(),
    ): ExitTransition {
        if (reduceMotion) return reducedExit()
        return scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
            targetScale = 0.94f,
        ) + fadeOut(animationSpec = motionScheme.fastEffectsSpec())
    }
}
