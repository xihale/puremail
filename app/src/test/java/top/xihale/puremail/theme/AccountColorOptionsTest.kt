package top.xihale.puremail.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class AccountColorOptionsTest {
    @Test
    fun accountColorOptionsMatchPaletteAndHaveUniqueResources() {
        assertEquals(12, ACCOUNT_COLOR_OPTIONS.size)
        assertEquals(ACCOUNT_COLOR_OPTIONS.map { it.color }, ACCOUNT_COLORS)
        assertEquals(ACCOUNT_COLOR_OPTIONS.size, ACCOUNT_COLOR_OPTIONS.map { it.color }.toSet().size)
        assertEquals(ACCOUNT_COLOR_OPTIONS.size, ACCOUNT_COLOR_OPTIONS.map { it.labelRes }.toSet().size)
        assertTrue(ACCOUNT_COLOR_OPTIONS.all { it.labelRes != 0 })
    }

    @Test
    fun findHighlightTokensMeetWcagAaContrastAcrossThemes() {
        val lightActiveRatio =
            contrastRatio(
                foreground = FindHighlightActiveTextLight,
                background = FindHighlightActiveBackgroundLight,
            )
        assertTrue("Light active highlight contrast $lightActiveRatio < 4.5", lightActiveRatio >= 4.5)

        val darkActiveRatio =
            contrastRatio(
                foreground = FindHighlightActiveTextDark,
                background = FindHighlightActiveBackgroundDark,
            )
        assertTrue("Dark active highlight contrast $darkActiveRatio < 4.5", darkActiveRatio >= 4.5)

        val lightInactiveBg =
            FindHighlightInactiveBackgroundLight.compositeOver(OpenMailboxLightColorScheme.surfaceContainerLow)
        val lightInactiveRatio = contrastRatio(OpenMailboxLightColorScheme.onSurface, lightInactiveBg)
        assertTrue("Light inactive highlight contrast $lightInactiveRatio < 4.5", lightInactiveRatio >= 4.5)

        val darkInactiveBg =
            FindHighlightInactiveBackgroundDark.compositeOver(OpenMailboxDarkColorScheme.surfaceContainerLow)
        val darkInactiveRatio = contrastRatio(OpenMailboxDarkColorScheme.onSurface, darkInactiveBg)
        assertTrue("Dark inactive highlight contrast $darkInactiveRatio < 4.5", darkInactiveRatio >= 4.5)

        val pureDarkInactiveBg =
            FindHighlightInactiveBackgroundDark.compositeOver(OpenMailboxPureDarkColorScheme.surfaceContainerLow)
        val pureDarkInactiveRatio = contrastRatio(OpenMailboxPureDarkColorScheme.onSurface, pureDarkInactiveBg)
        assertTrue("Pure Dark inactive highlight contrast $pureDarkInactiveRatio < 4.5", pureDarkInactiveRatio >= 4.5)
    }

    private fun linearize(channel: Float): Double {
        val c = channel.toDouble().coerceIn(0.0, 1.0)
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = luminance(foreground)
        val l2 = luminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
