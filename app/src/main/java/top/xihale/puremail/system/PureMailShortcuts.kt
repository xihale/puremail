package top.xihale.puremail.system

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import top.xihale.puremail.MainActivity
import top.xihale.puremail.R
import top.xihale.puremail.core.Account

/**
 * Manages PureMail's App Shortcut actions and dynamic per-account quick-compose shortcuts.
 *
 * Static shortcuts (Compose, Search, Inbox) are declared in `res/xml/shortcuts.xml`.
 * Dynamic shortcuts fill any remaining launcher slots up to
 * [ShortcutManagerCompat.getMaxShortcutCountPerActivity].
 */
object PureMailShortcuts {

    private const val TAG = "PureMailShortcuts"

    const val ACTION_SHORTCUT_COMPOSE = "top.xihale.puremail.action.SHORTCUT_COMPOSE"
    const val ACTION_SHORTCUT_SEARCH = "top.xihale.puremail.action.SHORTCUT_SEARCH"
    const val ACTION_SHORTCUT_INBOX = "top.xihale.puremail.action.SHORTCUT_INBOX"

    const val EXTRA_ACCOUNT_ID = "top.xihale.puremail.extra.ACCOUNT_ID"

    const val STATIC_SHORTCUT_COMPOSE_ID = "shortcut_compose"
    const val STATIC_SHORTCUT_SEARCH_ID = "shortcut_search"
    const val STATIC_SHORTCUT_INBOX_ID = "shortcut_inbox"

    internal const val STATIC_SHORTCUT_COUNT = 3
    private const val DYNAMIC_COMPOSE_PREFIX = "compose_account_"
    private const val MAX_SHORT_LABEL_LENGTH = 20

    /**
     * Publishes dynamic per-account quick-compose shortcuts for [accounts],
     * respecting the launcher's maximum shortcut count and handling OEM errors safely.
     */
    fun updateAccountShortcuts(
        context: Context,
        accounts: List<Account>,
        customNames: Map<String, String> = emptyMap(),
    ) {
        val appContext = context.applicationContext
        runCatching {
            val maxCount = ShortcutManagerCompat.getMaxShortcutCountPerActivity(appContext)
            val availableSlots = computeDynamicShortcutSlots(maxCount)

            if (accounts.isEmpty() || availableSlots <= 0) {
                ShortcutManagerCompat.removeAllDynamicShortcuts(appContext)
                return
            }

            val icon = IconCompat.createWithResource(appContext, R.drawable.ic_shortcut_compose)
            val shortcuts = accounts.take(availableSlots).mapIndexed { index, account ->
                val shortLabel = resolveAccountShortcutShortLabel(account, customNames)
                val longLabel = appContext.getString(R.string.shortcut_compose_account_long, account.email)
                val intent = Intent(appContext, MainActivity::class.java).apply {
                    action = ACTION_SHORTCUT_COMPOSE
                    putExtra(EXTRA_ACCOUNT_ID, account.id)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                ShortcutInfoCompat.Builder(appContext, dynamicShortcutIdForAccount(account.id))
                    .setShortLabel(shortLabel)
                    .setLongLabel(longLabel)
                    .setIcon(icon)
                    .setIntent(intent)
                    .setRank(index)
                    .build()
            }

            ShortcutManagerCompat.setDynamicShortcuts(appContext, shortcuts)
        }.onFailure { err ->
            Log.w(TAG, "Failed to update dynamic shortcuts: ${err.message}", err)
        }
    }

    /**
     * Reports shortcut usage to the launcher for ranking/prediction without throwing.
     */
    fun reportShortcutUsed(context: Context, shortcutId: String) {
        if (shortcutId.isBlank()) return
        runCatching {
            ShortcutManagerCompat.reportShortcutUsed(context.applicationContext, shortcutId)
        }.onFailure { err ->
            Log.w(TAG, "Failed to report shortcut usage ($shortcutId): ${err.message}")
        }
    }

    internal fun computeDynamicShortcutSlots(
        maxShortcutCount: Int,
        staticShortcutCount: Int = STATIC_SHORTCUT_COUNT,
    ): Int = (maxShortcutCount - staticShortcutCount).coerceAtLeast(0)

    internal fun dynamicShortcutIdForAccount(accountId: String): String =
        "$DYNAMIC_COMPOSE_PREFIX$accountId"

    internal fun resolveAccountShortcutShortLabel(
        account: Account,
        customNames: Map<String, String> = emptyMap(),
    ): String {
        val candidate = customNames[account.id]?.trim()?.takeIf { it.isNotEmpty() }
            ?: account.displayName.trim().takeIf { it.isNotEmpty() }
            ?: account.email.substringBefore('@').trim().takeIf { it.isNotEmpty() }
            ?: account.email.trim()
        return candidate.take(MAX_SHORT_LABEL_LENGTH)
    }
}
