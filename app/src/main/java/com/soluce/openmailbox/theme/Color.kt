package com.soluce.openmailbox.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/**
 * OpenMailbox brand accent extracted from Stitch (`assets/1585307ca8bb46289b6b14d782e153a9`).
 */
val BrandCerulean = Color(0xFF109BE6)
val PrimaryFixedLight = Color(0xFFCCE5FF)
val OnPrimaryFixedLight = Color(0xFF001E31)

/**
 * Light ColorScheme — Stitch Cerulean `#109BE6` FIDELITY fallback when Dynamic Color is off
 * or on Android < 12.
 */
val OpenMailboxLightColorScheme = lightColorScheme(
    primary = Color(0xFF006497),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCE5FF),
    onPrimaryContainer = Color(0xFF002F4A),
    secondary = Color(0xFF496171),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE6F9),
    onSecondaryContainer = Color(0xFF324A59),
    tertiary = Color(0xFF8A5100),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCBD),
    onTertiaryContainer = Color(0xFF2C1600),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF191C1E),
    surface = Color(0xFFF7F9FC),
    onSurface = Color(0xFF191C1E),
    surfaceVariant = Color(0xFFECEEF1),
    onSurfaceVariant = Color(0xFF3F4851),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F4F7),
    surfaceContainer = Color(0xFFECEEF1),
    surfaceContainerHigh = Color(0xFFE6E8EB),
    surfaceContainerHighest = Color(0xFFE0E3E6),
    outline = Color(0xFF6F7882),
    outlineVariant = Color(0xFFBEC7D2),
    inverseSurface = Color(0xFF2D3133),
    inverseOnSurface = Color(0xFFEFF1F4),
    inversePrimary = Color(0xFF92CCFF),
    scrim = Color(0xFF000000),
)

/**
 * Dark ColorScheme — Stitch Cerulean `#109BE6` FIDELITY dark tonal palette.
 */
val OpenMailboxDarkColorScheme = darkColorScheme(
    primary = Color(0xFF92CCFF),
    onPrimary = Color(0xFF003351),
    primaryContainer = Color(0xFF004B73),
    onPrimaryContainer = Color(0xFFCCE5FF),
    secondary = Color(0xFFB1CADC),
    onSecondary = Color(0xFF1C3342),
    secondaryContainer = Color(0xFF324A59),
    onSecondaryContainer = Color(0xFFCCE6F9),
    tertiary = Color(0xFFFFB86F),
    onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF693C00),
    onTertiaryContainer = Color(0xFFFFDCBD),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111416),
    onBackground = Color(0xFFE1E2E6),
    surface = Color(0xFF111416),
    onSurface = Color(0xFFE1E2E6),
    surfaceVariant = Color(0xFF1D2023),
    onSurfaceVariant = Color(0xFFBEC7D2),
    surfaceContainerLowest = Color(0xFF0C0F11),
    surfaceContainerLow = Color(0xFF191C1E),
    surfaceContainer = Color(0xFF1D2023),
    surfaceContainerHigh = Color(0xFF272B2E),
    surfaceContainerHighest = Color(0xFF323639),
    outline = Color(0xFF89929B),
    outlineVariant = Color(0xFF3F4851),
    inverseSurface = Color(0xFFE1E2E6),
    inverseOnSurface = Color(0xFF2D3133),
    inversePrimary = Color(0xFF006497),
    scrim = Color(0xFF000000),
)

val OpenMailboxPureDarkColorScheme = OpenMailboxDarkColorScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0D0F10),
    surfaceContainer = Color(0xFF141719),
)

/**
 * Preserved OpenMailbox multi-account dot palette (12 distinct hues).
 */
val ACCOUNT_COLORS: List<Color> = listOf(
    Color(0xFF109BE6), // Blue
    Color(0xFF34C759), // Green
    Color(0xFFFF9500), // Orange
    Color(0xFFAF52DE), // Purple
    Color(0xFFFF2D55), // Pink
    Color(0xFF5AC8FA), // Cyan
    Color(0xFFFFCC00), // Yellow
    Color(0xFF8E8E93), // Grey
    Color(0xFF5856D6), // Indigo
    Color(0xFFFF3B30), // Red
    Color(0xFFA2845E), // Brown
    Color(0xFF00C7BE), // Mint
)

/**
 * Deterministic contact avatar fallback hues.
 */
val AVATAR_COLORS: List<Color> = listOf(
    Color(0xFF5E8BDE),
    Color(0xFF3FAE8C),
    Color(0xFFD9822B),
    Color(0xFF9B6BD3),
    Color(0xFFD4577B),
    Color(0xFF4AA3C9),
    Color(0xFF8A9A3B),
    Color(0xFFC46A4F),
)

fun avatarColorFor(seed: String): Color {
    if (seed.isBlank()) return AVATAR_COLORS.first()
    val index = abs(seed.lowercase().hashCode()) % AVATAR_COLORS.size
    return AVATAR_COLORS[index]
}

fun accountColorFromArgb(argb: Long): Color =
    if (argb == 0L) ACCOUNT_COLORS.first() else Color(argb.toInt())
