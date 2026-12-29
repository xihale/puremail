package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.xihale.puremail.theme.OpenMailboxSpacing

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

/**
 * Exposes active/selected toggle state on custom icon or formatting toolbar toggle buttons
 * so TalkBack announces whether the control is currently active.
 */
fun Modifier.toggleButtonSemantics(active: Boolean): Modifier =
    semantics {
        selected = active
    }

/**
 * Single-focus-stop accessible toggle row for [Role.Switch] and [Role.Checkbox] controls.
 *
 * Applies [Modifier.toggleable] to the whole row, enforces a `48.dp` minimum touch target,
 * and sets `onCheckedChange = null` on the inner control so TalkBack announces the row's
 * label, subtitle, and checked state as one coherent focus stop.
 */
@Composable
fun SemanticToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    role: Role,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    switchThumbContent: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier =
            modifier
                .heightIn(min = StationeryMinTouchTarget)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = role,
                    onValueChange = onCheckedChange,
                ).padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
    ) {
        if (role == Role.Checkbox) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
            )
            content()
        } else {
            content()
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = switchThumbContent,
            )
        }
    }
}

/**
 * Single-focus-stop accessible radio option row for [Role.RadioButton] controls.
 *
 * Applies [Modifier.selectable] to the whole row, enforces a `48.dp` minimum touch target,
 * and sets `onClick = null` on the inner [RadioButton] so TalkBack announces the row's
 * label, description, and selected state as one coherent focus stop.
 */
@Composable
fun SemanticRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingRadio: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier =
            modifier
                .heightIn(min = StationeryMinTouchTarget)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(contentPadding),
        verticalAlignment = verticalAlignment,
        horizontalArrangement = horizontalArrangement,
    ) {
        if (leadingRadio) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
            content()
        } else {
            content()
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
        }
    }
}
