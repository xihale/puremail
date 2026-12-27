package top.xihale.puremail.push

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PermissionHelpersTest {
    @Test
    fun isNotificationPermissionGranted_returnsTrueWhenGrantedAndEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        shadowOf(nm).setNotificationsEnabled(true)

        assertTrue(isNotificationPermissionGranted(app))
        assertTrue(NotificationHelper(app).hasNotificationPermission())
    }

    @Test
    fun isNotificationPermissionGranted_returnsFalseWhenRuntimePermissionDenied() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        shadowOf(nm).setNotificationsEnabled(true)

        assertFalse(isNotificationPermissionGranted(app))
        assertFalse(NotificationHelper(app).hasNotificationPermission())
    }

    @Test
    fun isNotificationPermissionGranted_returnsFalseWhenSystemNotificationsDisabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        shadowOf(nm).setNotificationsEnabled(false)

        assertFalse(isNotificationPermissionGranted(app))
        assertFalse(NotificationHelper(app).hasNotificationPermission())
    }

    @Test
    @Config(sdk = [32])
    fun isNotificationPermissionGranted_preTiramisuFollowsSystemNotificationToggle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)

        assertTrue(isNotificationPermissionGranted(app))
        assertTrue(NotificationHelper(app).hasNotificationPermission())

        shadowOf(nm).setNotificationsEnabled(false)

        assertFalse(isNotificationPermissionGranted(app))
        assertFalse(NotificationHelper(app).hasNotificationPermission())
    }

    @Test
    fun openAppNotificationSettings_launchesAppNotificationSettingsIntent() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        openAppNotificationSettings(activity)

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent.action)
        assertEquals(activity.packageName, startedIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }
}
