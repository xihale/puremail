package top.xihale.puremail.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/**
 * Marks a composable as a polite accessibility live region so TalkBack announces
 * asynchronous errors, connection diagnostics, and warnings without interrupting speech.
 *
 * When [mergeDescendants] is true, descendant semantics nodes are merged so multi-part
 * status messages announce as a single coherent update.
 */
fun Modifier.politeLiveRegion(mergeDescendants: Boolean = false): Modifier =
    semantics(mergeDescendants = mergeDescendants) {
        liveRegion = LiveRegionMode.Polite
    }
