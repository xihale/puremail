package com.soluce.openmailbox.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.soluce.openmailbox.data.ThemePreference

val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Root Material 3 Expressive theme for OpenMailbox.
 * Uses Android 12+ Dynamic Color when enabled, falling back to the Stitch Cerulean `#109BE6`
 * tonal palette, and applies `MotionScheme.expressive()` (or `standard()` when `reduceMotion` is on).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OpenMailboxTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    dynamicColor: Boolean = true,
    pureDark: Boolean = false,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    val context = LocalContext.current
    val baseScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> OpenMailboxDarkColorScheme
        else -> OpenMailboxLightColorScheme
    }

    val colorScheme = when {
        darkTheme && pureDark -> baseScheme.copy(
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF0D0F10),
            surfaceContainer = Color(0xFF141719),
        )
        darkTheme -> {
            // dynamicDarkColorScheme() on Android 12+ maps surfaceContainerLowest to #000000,
            // which causes elevated cards to invert to pure black when pureDark is off.
            val lowest = baseScheme.surfaceContainerLowest
            if (lowest == Color(0xFF000000) || (lowest.red < 0.03f && lowest.green < 0.03f && lowest.blue < 0.03f)) {
                baseScheme.copy(surfaceContainerLowest = baseScheme.surfaceContainerLow)
            } else {
                baseScheme
            }
        }
        else -> baseScheme
    }

    val motionScheme = if (reduceMotion) {
        MotionScheme.standard()
    } else {
        MotionScheme.expressive()
    }

    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            typography = OpenMailboxTypography,
            shapes = OpenMailboxShapes,
            motionScheme = motionScheme,
            content = content,
        )
    }
}
