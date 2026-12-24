package top.xihale.puremail.push

import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import top.xihale.puremail.R

/**
 * SharedPreferences-backed configuration for background IMAP push service.
 * Ported directly from the removed Expo `mail-push` module.
 */
object PushPreferences {
    private const val PREFS_NAME = "mail-push"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_TITLE = "title"
    private const val KEY_TEXT = "text"
    private const val KEY_CHANNEL_NAME = "channelName"
    private const val KEY_STOPPED_TEXT = "stoppedText"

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

    fun title(context: Context): String =
        prefs(context).getString(KEY_TITLE, null)
            ?: context.getString(R.string.push_service_title)

    fun text(context: Context): String =
        prefs(context).getString(KEY_TEXT, null)
            ?: context.getString(R.string.push_service_text)

    fun channelName(context: Context): String =
        prefs(context).getString(KEY_CHANNEL_NAME, null)
            ?: context.getString(R.string.channel_push_service_name)

    fun stoppedText(context: Context): String =
        prefs(context).getString(KEY_STOPPED_TEXT, null)
            ?: context.getString(R.string.push_service_stopped_text)

    fun configure(
        context: Context,
        enabled: Boolean,
        title: String? = null,
        text: String? = null,
        channelName: String? = null,
        stoppedText: String? = null,
    ) {
        prefs(context).edit {
            putBoolean(KEY_ENABLED, enabled)
            if (title != null) putString(KEY_TITLE, title)
            if (text != null) putString(KEY_TEXT, text)
            if (channelName != null) putString(KEY_CHANNEL_NAME, channelName)
            if (stoppedText != null) putString(KEY_STOPPED_TEXT, stoppedText)
        }
    }
}
