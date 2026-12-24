package top.xihale.puremail.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Minimum window width (dp) to enable the side-by-side Inbox + Reader two-pane layout. */
internal const val TWO_PANE_MIN_WIDTH_DP = 720

/** Comfortable editorial reading width for standalone screens on landscape / wide displays. */
val AdaptiveReaderMaxWidth: Dp = 720.dp

/** Comfortable form / settings column width on landscape / wide displays. */
val AdaptiveFormMaxWidth: Dp = 680.dp

/** Returns `true` when the device is currently in landscape orientation. */
@Composable
fun isLandscapeOrientation(): Boolean = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

/**
 * Returns `true` when the window is wide enough (`>= 720dp`) for a side-by-side
 * list-detail layout (most modern phones in landscape, foldables, and tablets).
 */
@Composable
fun isTwoPaneLayout(): Boolean = LocalWindowInfo.current.containerDpSize.width >= TWO_PANE_MIN_WIDTH_DP.dp

/**
 * Applies horizontal display-cutout safe insets so camera notches in landscape
 * never clip edge content or toolbars.
 */
@Composable
fun Modifier.horizontalCutoutPadding(): Modifier = this.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

/**
 * Centers content horizontally within [maxWidth] on wide/landscape displays while
 * respecting horizontal display-cutout insets and filling width on compact screens.
 */
@Composable
fun AdaptiveCenteredBox(
    modifier: Modifier = Modifier,
    maxWidth: Dp = AdaptiveReaderMaxWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .horizontalCutoutPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .widthIn(max = maxWidth),
            content = content,
        )
    }
}

/**
 * Constrains a full-width top bar or header row to [maxWidth] centered horizontally
 * on wide/landscape screens while respecting horizontal display-cutout insets.
 */
@Composable
fun AdaptiveCenteredRowContainer(
    modifier: Modifier = Modifier,
    maxWidth: Dp = AdaptiveReaderMaxWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalCutoutPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = maxWidth),
            content = content,
        )
    }
}
