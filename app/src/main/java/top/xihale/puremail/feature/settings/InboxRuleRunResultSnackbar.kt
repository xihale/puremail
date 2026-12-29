package top.xihale.puremail.feature.settings

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.util.UserFacingError
import top.xihale.puremail.util.UserFacingErrorMapper

internal fun resolveInboxRuleRunResultMessage(
    result: InboxRuleRunResult,
    resolveString: (Int) -> String,
    resolveQuantityString: (Int, Int) -> String,
): String =
    when {
        result.skippedMissingFolder && result.matchedCount == 0 -> {
            resolveString(R.string.inbox_rules_run_skipped_missing_folder)
        }

        result.matchedCount == 0 -> {
            resolveString(R.string.inbox_rules_run_none_matched)
        }

        else -> {
            resolveQuantityString(R.plurals.inbox_rules_run_matched_count, result.matchedCount)
        }
    }

internal fun showInboxRuleRunResultSnackbar(
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    resources: Resources,
    result: InboxRuleRunResult,
    onUndo: suspend (List<InboxRuleUndoEntry>) -> Result<Int>,
    showUndoErrorSnackbar: Boolean = true,
) {
    showInboxRuleRunResultSnackbar(
        scope = scope,
        snackbarHostState = snackbarHostState,
        result = result,
        resolveString = { resId -> resources.getString(resId) },
        resolveQuantityString = { resId, count -> resources.getQuantityString(resId, count, count) },
        onUndo = onUndo,
        resolveError = { error -> error.resolve(resources) },
        showUndoErrorSnackbar = showUndoErrorSnackbar,
    )
}

internal fun showInboxRuleRunResultSnackbar(
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    result: InboxRuleRunResult,
    resolveString: (Int) -> String,
    resolveQuantityString: (Int, Int) -> String,
    onUndo: suspend (List<InboxRuleUndoEntry>) -> Result<Int>,
    resolveError: (UserFacingError) -> String = { error -> resolveString(error.messageRes) },
    showUndoErrorSnackbar: Boolean = true,
) {
    scope.launch {
        snackbarHostState.currentSnackbarData?.dismiss()
        val message =
            resolveInboxRuleRunResultMessage(
                result = result,
                resolveString = resolveString,
                resolveQuantityString = resolveQuantityString,
            )
        val actionLabel =
            if (result.undoEntries.isNotEmpty()) {
                resolveString(R.string.inbox_rules_undo)
            } else {
                null
            }
        val outcome =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = actionLabel,
                duration = SnackbarDuration.Long,
            )
        if (outcome == SnackbarResult.ActionPerformed && result.undoEntries.isNotEmpty()) {
            onUndo(result.undoEntries)
                .onSuccess {
                    snackbarHostState.showSnackbar(
                        message = resolveString(R.string.inbox_rules_run_undone),
                        duration = SnackbarDuration.Short,
                    )
                }.onFailure { error ->
                    if (showUndoErrorSnackbar) {
                        val mapped =
                            UserFacingErrorMapper.map(
                                error = error,
                                fallbackRes = R.string.inbox_rules_undo_failed,
                            )
                        snackbarHostState.showSnackbar(
                            message = resolveError(mapped),
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
        }
    }
}
