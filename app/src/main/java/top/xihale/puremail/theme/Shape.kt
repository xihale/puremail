package top.xihale.puremail.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Material 3 Expressive corner scale aligned with `DESIGN.md` §4.
 */
val OpenMailboxShapes =
    Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

/**
 * Spacing scale aligned with `DESIGN.md` §4.
 */
object OpenMailboxSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val segmentedGap = 2.dp
}

/**
 * M3 Expressive segmented card item shape: 20.dp outer corners on first/last item,
 * 4.dp inner corners between adjacent items in a group.
 */
fun segmentedItemShape(
    index: Int,
    count: Int,
): Shape {
    val outer = 20.dp
    val inner = 4.dp
    return when {
        count <= 1 -> {
            RoundedCornerShape(outer)
        }

        index == 0 -> {
            RoundedCornerShape(
                topStart = outer,
                topEnd = outer,
                bottomStart = inner,
                bottomEnd = inner,
            )
        }

        index == count - 1 -> {
            RoundedCornerShape(
                topStart = inner,
                topEnd = inner,
                bottomStart = outer,
                bottomEnd = outer,
            )
        }

        else -> {
            RoundedCornerShape(inner)
        }
    }
}
