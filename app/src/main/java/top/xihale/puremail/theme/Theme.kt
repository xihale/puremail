package top.xihale.puremail.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import top.xihale.puremail.ui.motion.PureMailMotion
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import top.xihale.puremail.data.ThemePreference

val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Root Material 3 Expressive theme for PureMail.
 * Defaults to the signature Things 3 tactile paper-on-tray palette (`dynamicColor = false`),
 * while supporting optional Android 12+ Material You Dynamic Color when enabled by the user.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PureMailTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    dynamicColor: Boolean = false,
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
    val colorScheme = remember(darkTheme, dynamicColor, pureDark, context) {
        val baseScheme = when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> OpenMailboxDarkColorScheme
            else -> OpenMailboxLightColorScheme
        }

        when {
            darkTheme && pureDark -> baseScheme.copy(
                background = Color(0xFF000000),
                surface = Color(0xFF000000),
                surfaceContainerLowest = Color(0xFF000000),
                surfaceContainerLow = Color(0xFF111214),
                surfaceContainer = Color(0xFF191B1E),
                surfaceContainerHigh = Color(0xFF212428),
                surfaceContainerHighest = Color(0xFF2A2D32),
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
    }

    val motionScheme = remember(reduceMotion) {
        if (reduceMotion) {
            PureMailMotion.ReducedMotionScheme
        } else {
            MotionScheme.expressive()
        }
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
