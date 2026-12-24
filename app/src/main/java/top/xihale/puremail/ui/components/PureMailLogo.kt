package top.xihale.puremail.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.theme.OpenMailboxDarkColorScheme
import top.xihale.puremail.theme.OpenMailboxLightColorScheme

private val IconBgTop = Color(0xFF0083CA)
private val IconBgBottom = Color(0xFF1CAFFF)
private val GlassBlueLight = Color(0xFF0EA5E9)
private val GlassBlueDeep = Color(0xFF0284C7)

/**
 * PureMail sculpted layered translucent envelope mark matching `assets/icon.png` and
 * `assets/adaptive-icon.png` 1:1.
 *
 * When [frostedWhite] is true, draws the pure frosted-white layered envelope designed to sit
 * over the signature `#0083CA -> #1CAFFF` rounded squircle ([PureMailAppIconBadge]).
 */
@Composable
fun PureMailLogo(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(size * 0.24f),
    containerColor: Color = Color.Transparent,
    border: BorderStroke? = null,
    contentDescription: String? = null,
    frostedWhite: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val isLight = scheme.surface.luminance() >= 0.5f
    val isDynamic =
        scheme.primary != OpenMailboxLightColorScheme.primary &&
            scheme.primary != OpenMailboxDarkColorScheme.primary

    val backTopColor: Color
    val backBottomColor: Color
    val frontTopColor: Color
    val frontBottomColor: Color
    val rimTopColor: Color
    val rimBottomColor: Color

    when {
        frostedWhite -> {
            backTopColor = Color.White.copy(alpha = 0.62f)
            backBottomColor = Color.White.copy(alpha = 0.42f)
            frontTopColor = Color.White.copy(alpha = 0.90f)
            frontBottomColor = Color.White.copy(alpha = 0.78f)
            rimTopColor = Color.White.copy(alpha = 0.72f)
            rimBottomColor = Color.White.copy(alpha = 0.28f)
        }

        isDynamic -> {
            backTopColor = scheme.primary.copy(alpha = if (isLight) 0.48f else 0.52f)
            backBottomColor = scheme.primary.copy(alpha = if (isLight) 0.34f else 0.36f)
            frontTopColor = scheme.primary.copy(alpha = if (isLight) 0.88f else 0.92f)
            frontBottomColor = scheme.primary.copy(alpha = if (isLight) 0.72f else 0.78f)
            rimTopColor = Color.White.copy(alpha = if (isLight) 0.65f else 0.42f)
            rimBottomColor = Color.White.copy(alpha = 0.14f)
        }

        else -> {
            backTopColor = GlassBlueLight.copy(alpha = if (isLight) 0.56f else 0.54f)
            backBottomColor = GlassBlueDeep.copy(alpha = if (isLight) 0.42f else 0.38f)
            frontTopColor = (if (isLight) Color(0xFF0A95E6) else Color(0xFFE6F4FF)).copy(alpha = if (isLight) 0.86f else 0.88f)
            frontBottomColor = (if (isLight) Color(0xFF0277C8) else Color(0xFFB5E0FF)).copy(alpha = if (isLight) 0.74f else 0.74f)
            rimTopColor = Color.White.copy(alpha = if (isLight) 0.68f else 0.48f)
            rimBottomColor = Color.White.copy(alpha = if (isLight) 0.20f else 0.16f)
        }
    }

    Surface(
        modifier =
            modifier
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
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = this.size.width
                        val h = this.size.height
                        val envW = w * 0.86f
                        val envH = envW * 0.78f
                        val left = (w - envW) / 2f
                        val top = (h - envH) / 2f
                        val right = left + envW
                        val bottom = top + envH
                        val cx = w / 2f
                        val cr = envH * 0.245f

                        val outerFrame =
                            Path().apply {
                                addRoundRect(
                                    RoundRect(
                                        rect = Rect(left = left, top = top, right = right, bottom = bottom),
                                        cornerRadius = CornerRadius(cr, cr),
                                    ),
                                )
                            }

                        // Soft curved overlapping lower fold matching `assets/icon.png`
                        val sideY = top + envH * 0.19f
                        val valleyY = top + envH * 0.525f
                        val frontFold =
                            Path().apply {
                                moveTo(left - 2f, sideY)
                                lineTo(cx - envW * 0.115f, valleyY - envH * 0.042f)
                                quadraticTo(
                                    cx,
                                    valleyY + envH * 0.025f,
                                    cx + envW * 0.115f,
                                    valleyY - envH * 0.042f,
                                )
                                lineTo(right + 2f, sideY)
                                lineTo(right + 2f, bottom + 2f)
                                lineTo(left - 2f, bottom + 2f)
                                close()
                            }

                        val backBrush =
                            Brush.verticalGradient(
                                colors = listOf(backTopColor, backBottomColor),
                                startY = top,
                                endY = bottom,
                            )
                        val frontBrush =
                            Brush.linearGradient(
                                colors = listOf(frontTopColor, frontBottomColor),
                                start = Offset(left, bottom),
                                end = Offset(right, sideY),
                            )
                        val strokeW = (envW * 0.032f).coerceAtLeast(1f)
                        val rimBrush =
                            Brush.verticalGradient(
                                colors = listOf(rimTopColor, rimBottomColor),
                                startY = top,
                                endY = bottom,
                            )
                        val rimStroke = Stroke(width = strokeW)
                        val envTopLeft = Offset(left, top)
                        val envSize = Size(envW, envH)
                        val rimTopLeft = Offset(left + strokeW / 2f, top + strokeW / 2f)
                        val rimSize = Size(envW - strokeW, envH - strokeW)
                        val rimCorner = CornerRadius(cr - strokeW / 2f, cr - strokeW / 2f)

                        onDrawBehind {
                            clipPath(outerFrame) {
                                // Translucent back glass body
                                drawRect(
                                    brush = backBrush,
                                    topLeft = envTopLeft,
                                    size = envSize,
                                )

                                // Overlapping luminous front fold
                                drawPath(
                                    path = frontFold,
                                    brush = frontBrush,
                                )
                            }

                            // Subtle frosted rim sheen along outer envelope silhouette
                            drawRoundRect(
                                brush = rimBrush,
                                topLeft = rimTopLeft,
                                size = rimSize,
                                cornerRadius = rimCorner,
                                style = rimStroke,
                            )
                        }
                    },
        )
    }
}

/**
 * Full luminous app-icon badge faithfully echoing `assets/icon.png` for hero surfaces
 * (Onboarding welcome screen).
 */
@Composable
fun PureMailAppIconBadge(
    modifier: Modifier = Modifier,
    size: Dp = 80.dp,
) {
    val shape = RoundedCornerShape(size * 0.24f)
    val isLight = MaterialTheme.colorScheme.surface.luminance() >= 0.5f

    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = Color.Transparent,
        shadowElevation = if (isLight) 10.dp else 0.dp,
        border =
            BorderStroke(
                width = 0.5.dp,
                brush =
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                Color.White.copy(alpha = if (isLight) 0.40f else 0.26f),
                                Color.White.copy(alpha = 0.04f),
                            ),
                    ),
            ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val bgBrush =
                                Brush.verticalGradient(
                                    colors = listOf(IconBgTop, IconBgBottom),
                                    startY = 0f,
                                    endY = this.size.height,
                                )
                            onDrawBehind {
                                drawRect(brush = bgBrush)
                            }
                        },
            )
            PureMailLogo(
                size = size * 0.72f,
                frostedWhite = true,
                border = null,
            )
        }
    }
}
