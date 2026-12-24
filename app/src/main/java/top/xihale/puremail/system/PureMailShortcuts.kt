package top.xihale.puremail.system

import android.content.Context
import android.util.Log
import androidx.core.content.pm.ShortcutManagerCompat

/**
 * Manages PureMail's static App Shortcut actions.
 *
 * Static shortcuts (Compose, Search, Inbox) are declared in `res/xml/shortcuts.xml`.
 */
object PureMailShortcuts {
    private const val TAG = "PureMailShortcuts"

    const val ACTION_SHORTCUT_COMPOSE = "top.xihale.puremail.action.SHORTCUT_COMPOSE"
    const val ACTION_SHORTCUT_SEARCH = "top.xihale.puremail.action.SHORTCUT_SEARCH"
    const val ACTION_SHORTCUT_INBOX = "top.xihale.puremail.action.SHORTCUT_INBOX"

    const val STATIC_SHORTCUT_COMPOSE_ID = "shortcut_compose"
    const val STATIC_SHORTCUT_SEARCH_ID = "shortcut_search"
    const val STATIC_SHORTCUT_INBOX_ID = "shortcut_inbox"

    /**
     * Removes any previously published dynamic shortcuts (e.g. from older app versions)
     * so only the static shortcuts declared in `res/xml/shortcuts.xml` remain visible.
     */
    fun clearDynamicShortcuts(context: Context) {
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context.applicationContext)
        }.onFailure { err ->
            Log.w(TAG, "Failed to clear dynamic shortcuts: ${err.message}", err)
        }
    }

    /**
     * Reports shortcut usage to the launcher for ranking/prediction without throwing.
     */
    fun reportShortcutUsed(
        context: Context,
        shortcutId: String,
    ) {
        if (shortcutId.isBlank()) return
        runCatching {
            ShortcutManagerCompat.reportShortcutUsed(context.applicationContext, shortcutId)
        }.onFailure { err ->
            Log.w(TAG, "Failed to report shortcut usage ($shortcutId): ${err.message}")
        }
    }
}
