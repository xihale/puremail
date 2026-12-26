package top.xihale.puremail.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ThemeContrastTest {
    private fun linearize(channel: Float): Double {
        val c = channel.toDouble().coerceIn(0.0, 1.0)
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun contrastRatio(
        first: Color,
        second: Color,
    ): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun assertSchemeOnPairsMeetWcagAa(
        schemeName: String,
        scheme: ColorScheme,
    ) {
        val pairs =
            listOf(
                "primary/onPrimary" to (scheme.primary to scheme.onPrimary),
                "secondary/onSecondary" to (scheme.secondary to scheme.onSecondary),
                "tertiary/onTertiary" to (scheme.tertiary to scheme.onTertiary),
                "error/onError" to (scheme.error to scheme.onError),
            )
        pairs.forEach { (pairName, colors) ->
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue(
                "$schemeName $pairName contrast $ratio must be >= 4.5:1",
                ratio >= 4.5,
            )
        }
    }

    @Test
    fun lightDarkAndPureDarkSchemesMeetWcagAaOnPairs() {
        assertSchemeOnPairsMeetWcagAa("OpenMailboxLightColorScheme", OpenMailboxLightColorScheme)
        assertSchemeOnPairsMeetWcagAa("OpenMailboxDarkColorScheme", OpenMailboxDarkColorScheme)
        assertSchemeOnPairsMeetWcagAa("OpenMailboxPureDarkColorScheme", OpenMailboxPureDarkColorScheme)
    }

    @Test
    fun tertiaryAccentMeetsUiContrastAcrossSurfaces() {
        val schemes =
            listOf(
                "Light" to OpenMailboxLightColorScheme,
                "Dark" to OpenMailboxDarkColorScheme,
                "PureDark" to OpenMailboxPureDarkColorScheme,
            )
        schemes.forEach { (name, scheme) ->
            val onSurfaceRatio = contrastRatio(scheme.tertiary, scheme.surface)
            val onCardRatio = contrastRatio(scheme.tertiary, scheme.surfaceContainerLowest)
            assertTrue("$name tertiary vs surface contrast $onSurfaceRatio must be >= 3.0:1", onSurfaceRatio >= 3.0)
            assertTrue("$name tertiary vs card contrast $onCardRatio must be >= 3.0:1", onCardRatio >= 3.0)
        }
    }

    @Test
    fun avatarColorsMeetWcagAaWithContrastingForeground() {
        assertEquals(8, AVATAR_COLORS.size)
        AVATAR_COLORS.forEachIndexed { index, bgColor ->
            val fg = contrastingForegroundFor(bgColor)
            val ratio = contrastRatio(fg, bgColor)
            assertTrue(
                "AVATAR_COLORS[$index] contrast $ratio must be >= 4.5:1",
                ratio >= 4.5,
            )
        }
    }

    @Test
    fun accountColorOptionsMeetUiContrastWithContrastingForeground() {
        val darkInk = Color(0xFF1C2129)
        val white = Color(0xFFFFFFFF)
        val brightSwatches =
            setOf(
                R.string.account_color_yellow,
                R.string.account_color_cyan,
                R.string.account_color_mint,
                R.string.account_color_orange,
                R.string.account_color_green,
            )
        val darkSwatches =
            setOf(
                R.string.account_color_purple,
                R.string.account_color_indigo,
            )

        assertEquals(12, ACCOUNT_COLOR_OPTIONS.size)
        ACCOUNT_COLOR_OPTIONS.forEach { option ->
            val fg = contrastingForegroundFor(option.color)
            val ratio = contrastRatio(fg, option.color)
            assertTrue(
                "Account color option ${option.labelRes} contrast $ratio must be >= 3.0:1",
                ratio >= 3.0,
            )
            if (option.labelRes in brightSwatches) {
                assertEquals("Bright swatch ${option.labelRes} should use dark ink", darkInk, fg)
            }
            if (option.labelRes in darkSwatches) {
                assertEquals("Dark swatch ${option.labelRes} should use white", white, fg)
            }
        }
    }
}
