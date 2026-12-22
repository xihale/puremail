package top.xihale.puremail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Remembers a value computed from [compute] and refreshes it every time the current
 * lifecycle receives [Lifecycle.Event.ON_RESUME] (for example, when returning from
 * Android system settings or installing an external app).
 */
@Composable
fun <T> rememberOnResumeState(
    vararg keys: Any?,
    compute: () -> T,
): State<T> {
    val currentCompute by rememberUpdatedState(compute)
    val state = remember(*keys) { mutableStateOf(currentCompute()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state.value = currentCompute()
    }
    return state
}
