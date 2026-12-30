package top.xihale.puremail.push

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PushPreferencesTest {
    @Test
    fun isEnabled_defaultsToFalseAndReflectsSetEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)

        assertFalse(PushPreferences.isEnabled(app))

        PushPreferences.setEnabled(app, true)
        assertTrue(PushPreferences.isEnabled(app))

        PushPreferences.setEnabled(app, false)
        assertFalse(PushPreferences.isEnabled(app))
    }

    @Test
    fun isEnabled_returnsFalseWhenSystemNotificationsAreDisabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)

        PushPreferences.setEnabled(app, true)
        assertTrue(PushPreferences.isEnabled(app))

        shadowOf(nm).setNotificationsEnabled(false)
        assertFalse(PushPreferences.isEnabled(app))
    }

    @Test
    fun isEnabled_preservesStoredPreferenceInMailPushPrefsFile() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)

        app
            .getSharedPreferences("mail-push", Context.MODE_PRIVATE)
            .edit { putBoolean("enabled", true) }

        assertTrue(PushPreferences.isEnabled(app))
    }
}
