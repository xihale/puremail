package top.xihale.puremail.push

import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit

/**
 * SharedPreferences-backed enabled state for the background IMAP push service.
 */
object PushPreferences {
    private const val PREFS_NAME = "mail-push"
    private const val KEY_ENABLED = "enabled"

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false) &&
            NotificationManagerCompat.from(context.applicationContext).areNotificationsEnabled()

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }
}
