package top.xihale.puremail.feature.settings

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources

internal fun resolveSettingsFeedbackMessage(
    state: SettingsUiState,
    resolveString: (Int) -> String,
    resolveFormattedString: (Int, String) -> String = { resId, arg -> resolveString(resId).format(arg) },
): String? {
    val resolvedError =
        state.errorRes?.let(resolveString)
            ?: state.error?.takeIf { it.isNotBlank() }
    if (resolvedError != null) return resolvedError
    val statusRes = state.statusMessageRes ?: return null
    val statusArg = state.statusMessageArg
    return if (statusArg != null) {
        resolveFormattedString(statusRes, statusArg)
    } else {
        resolveString(statusRes)
    }
}

/**
 * Observes transient error and status fields on [SettingsUiState], displays them in a
 * Material 3 snackbar, and clears stale feedback when entering or leaving a settings route
 * that shares an activity-scoped [SettingsViewModel].
 */
@Composable
fun SettingsFeedbackHost(
    state: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    onClearFeedback: () -> Unit,
) {
    val resources = LocalResources.current
    val currentOnClearFeedback by rememberUpdatedState(onClearFeedback)
    val feedbackMessage =
        resolveSettingsFeedbackMessage(
            state = state,
            resolveString = { resId -> resources.getString(resId) },
            resolveFormattedString = { resId, arg -> resources.getString(resId, arg) },
        )

    var readyForFeedback by remember { mutableStateOf(feedbackMessage == null) }

    DisposableEffect(Unit) {
        currentOnClearFeedback()
        onDispose {
            currentOnClearFeedback()
        }
    }

    LaunchedEffect(readyForFeedback, feedbackMessage) {
        if (!readyForFeedback) {
            if (feedbackMessage == null) {
                readyForFeedback = true
            }
            return@LaunchedEffect
        }
        val message = feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = message,
            duration = SnackbarDuration.Short,
        )
        currentOnClearFeedback()
    }
}
