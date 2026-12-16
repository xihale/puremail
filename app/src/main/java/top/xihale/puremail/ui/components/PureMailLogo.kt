package top.xihale.puremail.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R

/**
 * Unified Material Design 3 brand mark for PureMail.
 *
 * Renders the exact same [R.drawable.ic_launcher_foreground] vector used by the
 * Android adaptive launcher icon, scaled 1.5x (108dp canvas -> 72dp adaptive crop)
 * so the in-app brand icon matches the home-screen icon 1:1.
 */
@Composable
fun PureMailLogo(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(size * 0.28f),
    containerColor: Color = defaultPureMailLogoContainerColor(),
    border: BorderStroke? = BorderStroke(
        width = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    ),
    contentDescription: String? = null,
) {
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = containerColor,
        border = border,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground),
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.requiredSize(size * 1.5f),
            )
        }
    }
}

@Composable
private fun defaultPureMailLogoContainerColor(): Color {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
}
