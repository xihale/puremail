package top.xihale.puremail.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import top.xihale.puremail.theme.OpenMailboxDarkColorScheme
import top.xihale.puremail.theme.OpenMailboxLightColorScheme

private val BrandIconBlue = Color(0xFF1858C7)
private val BrandIconFlapWhite = Color(0xFFFFFFFF)
private val BrandIconBodyIce = Color(0xFFD6E7FF)

/**
 * Unified high-contrast 2-tone brand mark for PureMail.
 *
 * Draws the exact same 2-shape minimalist rounded envelope geometry as
 * `ic_launcher_foreground.xml` / `ic_launcher_monochrome.xml` (no bottom triangle) on a rich
 * Inbox Blue tile (`#1858C7`) with crisp white paper tones (`#FFFFFF` flap: 6.44:1, `#D6E7FF`
 * body: 5.13:1 WCAG AA contrast). When Material You Dynamic Color is enabled, derives a rich
 * darkened tile from [MaterialTheme.colorScheme.primary] that guarantees >= 4.5:1 contrast.
 */
@Composable
fun PureMailLogo(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(size * 0.28f),
    containerColor: Color = defaultPureMailLogoContainerColor(),
    flapColor: Color = BrandIconFlapWhite,
    bodyColor: Color = defaultPureMailLogoBodyColor(containerColor),
    border: BorderStroke? = null,
    contentDescription: String? = null,
) {
    Surface(
        modifier = modifier
            .size(size)
            .let { base ->
                if (contentDescription != null) {
                    base.semantics { this.contentDescription = contentDescription }
                } else {
                    base
                }
            },
        shape = shape,
        color = containerColor,
        border = border,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Map the 72x72 adaptive-icon center crop ([18..90] of the 108x108 vector viewport)
            // directly onto the canvas so geometry matches ic_launcher_foreground 1:1.
            val scale = this.size.minDimension / 72f
            val offsetX = (this.size.width - 72f * scale) / 2f - 18f * scale
            val offsetY = (this.size.height - 72f * scale) / 2f - 18f * scale

            withTransform({
                translate(left = offsetX, top = offsetY)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                val clip = Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(left = 29f, top = 35f, right = 79f, bottom = 73f),
                            cornerRadius = CornerRadius(8.5f, 8.5f),
                        ),
                    )
                }
                val upperFlap = Path().apply {
                    moveTo(29f, 35f)
                    lineTo(79f, 35f)
                    lineTo(79f, 39.6f)
                    lineTo(56.6f, 53.4f)
                    quadraticTo(54f, 55.0f, 51.4f, 53.4f)
                    lineTo(29f, 39.6f)
                    close()
                }
                val lowerBody = Path().apply {
                    moveTo(29f, 43.2f)
                    lineTo(49.6f, 55.9f)
                    quadraticTo(54f, 58.6f, 58.4f, 55.9f)
                    lineTo(79f, 43.2f)
                    lineTo(79f, 73f)
                    lineTo(29f, 73f)
                    close()
                }

                clipPath(clip) {
                    drawPath(path = upperFlap, color = flapColor)
                    drawPath(path = lowerBody, color = bodyColor)
                }
            }
        }
    }
}

@Composable
private fun defaultPureMailLogoContainerColor(): Color {
    val primary = MaterialTheme.colorScheme.primary
    if (primary == OpenMailboxLightColorScheme.primary || primary == OpenMailboxDarkColorScheme.primary) {
        return BrandIconBlue
    }
    // Dynamic Color: ensure luminance <= 0.12 so white flap (>= 6.1:1) and tinted body (>= 4.5:1) pass WCAG AA.
    var tile = primary
    var steps = 0
    while (tile.luminance() > 0.12f && steps < 8) {
        tile = lerp(tile, Color.Black, 0.18f)
        steps++
    }
    return tile
}

@Composable
private fun defaultPureMailLogoBodyColor(containerColor: Color): Color {
    if (containerColor == BrandIconBlue) {
        return BrandIconBodyIce
    }
    return lerp(BrandIconFlapWhite, containerColor, 0.16f)
}
