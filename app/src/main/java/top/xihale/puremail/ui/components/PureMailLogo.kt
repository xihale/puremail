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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import top.xihale.puremail.theme.OpenMailboxDarkColorScheme
import top.xihale.puremail.theme.OpenMailboxLightColorScheme

private val BrandBlueStart = Color(0xFF0284C7)
private val BrandTealMid = Color(0xFF0D9488)
private val BrandAquaEnd = Color(0xFF14B8A6)

/**
 * Unified minimalist rounded-stroke brand mark for PureMail.
 *
 * Matches `ic_launcher_foreground.xml` / `ic_launcher_monochrome.xml` 1:1 on a transparent
 * canvas. Uses a blue-green gradient by default, or harmonizes with Material You Dynamic Color
 * when enabled.
 */
@Composable
fun PureMailLogo(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(size * 0.28f),
    containerColor: Color = Color.Transparent,
    border: BorderStroke? = null,
    contentDescription: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val isDynamic = scheme.primary != OpenMailboxLightColorScheme.primary &&
        scheme.primary != OpenMailboxDarkColorScheme.primary
    val gradientColors = if (isDynamic) {
        listOf(scheme.primary, scheme.tertiary)
    } else {
        listOf(BrandBlueStart, BrandTealMid, BrandAquaEnd)
    }
    val flapWashColor = (if (isDynamic) scheme.primary else BrandAquaEnd).copy(alpha = 0.14f)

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
            // Map the 54x54 center crop ([27..81] of the 108x108 vector viewport) onto canvas.
            val scale = this.size.minDimension / 54f
            val offsetX = (this.size.width - 54f * scale) / 2f - 27f * scale
            val offsetY = (this.size.height - 54f * scale) / 2f - 27f * scale

            withTransform({
                translate(left = offsetX, top = offsetY)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                val strokeBrush = Brush.linearGradient(
                    colors = gradientColors,
                    start = Offset(32f, 38f),
                    end = Offset(76f, 70f),
                )
                val strokeStyle = Stroke(
                    width = 4.2f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                val outerFrame = Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(left = 32f, top = 38f, right = 76f, bottom = 70f),
                            cornerRadius = CornerRadius(7.5f, 7.5f),
                        ),
                    )
                }
                val flapWash = Path().apply {
                    moveTo(32f, 38f)
                    lineTo(76f, 38f)
                    lineTo(76f, 42.5f)
                    lineTo(54f, 56.2f)
                    lineTo(32f, 42.5f)
                    close()
                }
                val vFlap = Path().apply {
                    moveTo(34.2f, 42.2f)
                    lineTo(51.4f, 54.4f)
                    quadraticTo(54f, 56.2f, 56.6f, 54.4f)
                    lineTo(73.8f, 42.2f)
                }

                clipPath(outerFrame) {
                    drawPath(path = flapWash, color = flapWashColor)
                }
                drawPath(path = outerFrame, brush = strokeBrush, style = strokeStyle)
                drawPath(path = vFlap, brush = strokeBrush, style = strokeStyle)
            }
        }
    }
}
