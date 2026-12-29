package top.xihale.puremail.theme

import androidx.annotation.StringRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import top.xihale.puremail.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Things 3 × PureMail signature micro-accents (`DESIGN.md` §2):
 * - Inbox Blue (`#1B66D8` Light / `#4C96FF` Dark)
 * - Verified Teal (`#0F766E` Light / `#3CC2B5` Dark)
 * - Today Yellow graphic accent (`#B57D00` Light / `#FFC933` Dark),
 *   text/warning icon (`#875B00` Light / `#FFC933` Dark), and
 *   warning container (`#FEF4D6` / `#7A5000` Light, `#3D3118` / `#FFC933` Dark)
 */
val BrandCerulean = Color(0xFF1B66D8)
val PrimaryFixedLight = Color(0xFFE8F1FF)
val OnPrimaryFixedLight = Color(0xFF0B3D91)

val ThingsTodayYellowLight = Color(0xFFB57D00)
val ThingsTodayYellowDark = Color(0xFFFFC933)
val ThingsTodayYellowTextLight = Color(0xFF875B00)
val ThingsTodayYellowTextDark = Color(0xFFFFC933)
val ThingsTodayYellowContainerLight = Color(0xFFFEF4D6)
val ThingsOnTodayYellowContainerLight = Color(0xFF7A5000)
val ThingsTodayYellowContainerDark = Color(0xFF3D3118)
val ThingsOnTodayYellowContainerDark = Color(0xFFFFC933)

/**
 * In-message find highlight tokens calibrated for WCAG AA contrast across Light, Dark, and Pure Dark themes.
 */
val FindHighlightInactiveBackgroundLight = Color(0x88FFE082)
val FindHighlightInactiveBackgroundDark = Color(0x55FFD54F)
val FindHighlightActiveBackgroundLight = Color(0xFFFFB300)
val FindHighlightActiveBackgroundDark = Color(0xFFFFB300)
val FindHighlightActiveTextLight = Color(0xFF1C1B1F)
val FindHighlightActiveTextDark = Color(0xFF1C1B1F)

/**
 * Light ColorScheme — Things 3 tactile paper-on-tray palette (`#F5F6F8` tray, `#FFFFFF` paper,
 * `#E4E7EC` hairline, Inbox Blue `#1B66D8`, Verified Teal `#0F766E`).
 */
val OpenMailboxLightColorScheme =
    lightColorScheme(
        primary = BrandCerulean,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = PrimaryFixedLight,
        onPrimaryContainer = OnPrimaryFixedLight,
        secondary = Color(0xFF4B5563),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFECEFF3),
        onSecondaryContainer = Color(0xFF1C2129),
        tertiary = Color(0xFF0F766E),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFE3F5F3),
        onTertiaryContainer = Color(0xFF0D4F49),
        error = Color(0xFFCC3333),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFDECEC),
        onErrorContainer = Color(0xFF8C1D1D),
        background = Color(0xFFF5F6F8),
        onBackground = Color(0xFF1C2129),
        surface = Color(0xFFF5F6F8),
        onSurface = Color(0xFF1C2129),
        surfaceVariant = Color(0xFFECEFF3),
        onSurfaceVariant = Color(0xFF586275),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFECEFF3),
        surfaceContainerHigh = Color(0xFFE5E9F0),
        surfaceContainerHighest = Color(0xFFDCE1E8),
        outline = Color(0xFF98A2B3),
        outlineVariant = Color(0xFFE4E7EC),
        inverseSurface = Color(0xFF1B1F25),
        inverseOnSurface = Color(0xFFF2F4F8),
        inversePrimary = Color(0xFF4C96FF),
        scrim = Color(0xFF000000),
    )

/**
 * Dark ColorScheme — Things 3 deep cool slate palette (`#1B1F25` tray, `#242932` elevated cards,
 * `#313844` hairline, Inbox Blue `#4C96FF`, Verified Teal `#3CC2B5`).
 */
val OpenMailboxDarkColorScheme =
    darkColorScheme(
        primary = Color(0xFF4C96FF),
        onPrimary = Color(0xFF062552),
        primaryContainer = Color(0xFF1E3252),
        onPrimaryContainer = Color(0xFFBFD9FF),
        secondary = Color(0xFF9AA3B2),
        onSecondary = Color(0xFF1B1F25),
        secondaryContainer = Color(0xFF2C323D),
        onSecondaryContainer = Color(0xFFE5EAF2),
        tertiary = Color(0xFF3CC2B5),
        onTertiary = Color(0xFF063733),
        tertiaryContainer = Color(0xFF193836),
        onTertiaryContainer = Color(0xFFA7EAE3),
        error = Color(0xFFFF6B6B),
        onError = Color(0xFF5C0A0A),
        errorContainer = Color(0xFF4A1F24),
        onErrorContainer = Color(0xFFFFD6D6),
        background = Color(0xFF1B1F25),
        onBackground = Color(0xFFF2F4F8),
        surface = Color(0xFF1B1F25),
        onSurface = Color(0xFFF2F4F8),
        surfaceVariant = Color(0xFF2C323D),
        onSurfaceVariant = Color(0xFFA3ACBB),
        surfaceContainerLowest = Color(0xFF242932),
        surfaceContainerLow = Color(0xFF242932),
        surfaceContainer = Color(0xFF2C323D),
        surfaceContainerHigh = Color(0xFF343B47),
        surfaceContainerHighest = Color(0xFF3E4654),
        outline = Color(0xFF687385),
        outlineVariant = Color(0xFF313844),
        inverseSurface = Color(0xFFF5F6F8),
        inverseOnSurface = Color(0xFF1C2129),
        inversePrimary = Color(0xFF2D7FF9),
        scrim = Color(0xFF000000),
    )

/**
 * Applies the canonical Pure Dark (OLED black) surface ladder to any dark [ColorScheme].
 */
fun ColorScheme.withPureDarkSurfaces(): ColorScheme =
    copy(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF111214),
        surfaceContainer = Color(0xFF191B1E),
        surfaceContainerHigh = Color(0xFF212428),
        surfaceContainerHighest = Color(0xFF2A2D32),
    )

val OpenMailboxPureDarkColorScheme = OpenMailboxDarkColorScheme.withPureDarkSurfaces()

@Immutable
data class AccountColorOption(
    val color: Color,
    @StringRes val labelRes: Int,
)

/**
 * Preserved OpenMailbox multi-account dot palette (12 distinct hues) paired with localized labels.
 */
val ACCOUNT_COLOR_OPTIONS: List<AccountColorOption> =
    listOf(
        AccountColorOption(Color(0xFF109BE6), R.string.account_color_blue),
        AccountColorOption(Color(0xFF34C759), R.string.account_color_green),
        AccountColorOption(Color(0xFFFF9500), R.string.account_color_orange),
        AccountColorOption(Color(0xFFAF52DE), R.string.account_color_purple),
        AccountColorOption(Color(0xFFFF2D55), R.string.account_color_pink),
        AccountColorOption(Color(0xFF5AC8FA), R.string.account_color_cyan),
        AccountColorOption(Color(0xFFFFCC00), R.string.account_color_yellow),
        AccountColorOption(Color(0xFF8E8E93), R.string.account_color_grey),
        AccountColorOption(Color(0xFF5856D6), R.string.account_color_indigo),
        AccountColorOption(Color(0xFFFF3B30), R.string.account_color_red),
        AccountColorOption(Color(0xFFA2845E), R.string.account_color_brown),
        AccountColorOption(Color(0xFF00C7BE), R.string.account_color_mint),
    )

/**
 * Preserved OpenMailbox multi-account dot palette (12 distinct hues).
 */
val ACCOUNT_COLORS: List<Color> = ACCOUNT_COLOR_OPTIONS.map { it.color }

/**
 * Deterministic contact avatar fallback hues calibrated to meet WCAG 2.1 AA (>= 4.5:1) against white.
 */
val AVATAR_COLORS: List<Color> =
    listOf(
        Color(0xFF3867C0),
        Color(0xFF1D7E62),
        Color(0xFFA85B0E),
        Color(0xFF7B4BB7),
        Color(0xFFB8375E),
        Color(0xFF1F779B),
        Color(0xFF62701E),
        Color(0xFFA84A2F),
    )

private val ContrastLightForeground = Color(0xFFFFFFFF)
private val ContrastDarkForeground = Color(0xFF1C2129)

private fun linearizeSrgbChannel(channel: Float): Double {
    val c = channel.toDouble().coerceIn(0.0, 1.0)
    return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

private fun wcagRelativeLuminance(color: Color): Double =
    0.2126 * linearizeSrgbChannel(color.red) +
        0.7152 * linearizeSrgbChannel(color.green) +
        0.0722 * linearizeSrgbChannel(color.blue)

private fun wcagContrastRatio(
    foreground: Color,
    background: Color,
): Double {
    val l1 = wcagRelativeLuminance(foreground)
    val l2 = wcagRelativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

/**
 * Compares WCAG 2.1 contrast of [background] against [lightForeground] (`#FFFFFF`) and
 * [darkForeground] (`#1C2129`), returning the higher-contrast foreground color.
 */
fun contrastingForegroundFor(
    background: Color,
    lightForeground: Color = ContrastLightForeground,
    darkForeground: Color = ContrastDarkForeground,
): Color {
    val lightContrast = wcagContrastRatio(lightForeground, background)
    val darkContrast = wcagContrastRatio(darkForeground, background)
    return if (lightContrast >= darkContrast) lightForeground else darkForeground
}

fun avatarColorFor(seed: String): Color {
    if (seed.isBlank()) return AVATAR_COLORS.first()
    val index = abs(seed.lowercase().hashCode()) % AVATAR_COLORS.size
    return AVATAR_COLORS[index]
}

fun accountColorFromArgb(argb: Long): Color = if (argb == 0L) ACCOUNT_COLORS.first() else Color(argb.toInt())
