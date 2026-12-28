package top.xihale.puremail.push

import android.Manifest
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.xihale.puremail.MainActivity
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationActionReceiverAppLockTest {
    private class UnloadedSettingsRepository(
        initial: UserSettings = UserSettings(appLockEnabled = false),
    ) : SettingsRepository {
        private val _settings = MutableStateFlow(initial)
        override val settings: StateFlow<UserSettings> = _settings.asStateFlow()
        private val _isLoaded = MutableStateFlow(false)
        override val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

        override suspend fun update(transform: (UserSettings) -> UserSettings) {
            _settings.value = transform(_settings.value)
        }
    }

    @Test
    fun shouldBlockNotificationAction_failsClosedWhenUnloadedOrAppLockEnabled() {
        assertTrue(NotificationActionReceiver.shouldBlockNotificationAction(settingsLoaded = false, appLockEnabled = false))
        assertTrue(NotificationActionReceiver.shouldBlockNotificationAction(settingsLoaded = false, appLockEnabled = true))
        assertTrue(NotificationActionReceiver.shouldBlockNotificationAction(settingsLoaded = true, appLockEnabled = true))
        assertFalse(NotificationActionReceiver.shouldBlockNotificationAction(settingsLoaded = true, appLockEnabled = false))
    }

    @Test
    fun onReceive_copyOtpBlockedWhenAppLockEnabledCancelsNotificationAndRoutesToMainActivity() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<PureMailApp>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
            app.container.settingsRepository.isLoaded
                .first { it }
            app.container.settingsRepository.setAppLockEnabled(true)

            val nm = app.getSystemService(NotificationManager::class.java)
            val clipboard = app.getSystemService(ClipboardManager::class.java)
            clipboard.clearPrimaryClip()

            val staleId = NotificationHelper.notificationIdForEmail("email-otp-locked")
            app.container.notificationHelper.ensureChannels()
            nm.notify(
                staleId,
                NotificationCompat
                    .Builder(app, NotificationHelper.CHANNEL_NEW_MAIL)
                    .setSmallIcon(R.drawable.ic_stat_puremail)
                    .setContentTitle("Stale OTP")
                    .build(),
            )
            assertNotNull(shadowOf(nm).getNotification(staleId))

            val intent =
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_COPY_OTP
                    putExtra(NotificationHelper.EXTRA_EMAIL_ID, "email-otp-locked")
                    putExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, staleId)
                    putExtra(NotificationHelper.EXTRA_VERIFICATION_CODE, "918273")
                }

            NotificationActionReceiver().onReceive(app, intent)

            assertFalse(clipboard.hasPrimaryClip())
            assertNull(shadowOf(nm).getNotification(staleId))
            val startedActivity = shadowOf(app).nextStartedActivity
            assertNotNull(startedActivity)
            assertEquals(MainActivity::class.java.name, startedActivity.component?.className)
        }

    @Test
    fun onReceive_copyOtpAllowedWhenAppLockDisabledWritesClipboardAndCancelsNotification() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<PureMailApp>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
            app.container.settingsRepository.isLoaded
                .first { it }
            app.container.settingsRepository.setAppLockEnabled(false)

            val nm = app.getSystemService(NotificationManager::class.java)
            val clipboard = app.getSystemService(ClipboardManager::class.java)
            clipboard.clearPrimaryClip()

            val notifId = NotificationHelper.notificationIdForEmail("email-otp-unlocked")
            app.container.notificationHelper.ensureChannels()
            nm.notify(
                notifId,
                NotificationCompat
                    .Builder(app, NotificationHelper.CHANNEL_NEW_MAIL)
                    .setSmallIcon(R.drawable.ic_stat_puremail)
                    .setContentTitle("OTP")
                    .build(),
            )

            val intent =
                Intent(app, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_COPY_OTP
                    putExtra(NotificationHelper.EXTRA_EMAIL_ID, "email-otp-unlocked")
                    putExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, notifId)
                    putExtra(NotificationHelper.EXTRA_VERIFICATION_CODE, "654321")
                }

            NotificationActionReceiver().onReceive(app, intent)

            assertTrue(clipboard.hasPrimaryClip())
            assertEquals(
                "654321",
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString(),
            )
            assertNull(shadowOf(nm).getNotification(notifId))
            assertNull(shadowOf(app).nextStartedActivity)
        }

    @Test
    fun onReceive_mailAndStreamActionsBlockedWhenAppLockEnabledCancelStaleNotifications() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<PureMailApp>()
            app.container.settingsRepository.isLoaded
                .first { it }
            app.container.settingsRepository.setAppLockEnabled(true)

            val nm = app.getSystemService(NotificationManager::class.java)
            app.container.notificationHelper.ensureChannels()

            val actions =
                listOf(
                    NotificationActionReceiver.ACTION_MARK_READ,
                    NotificationActionReceiver.ACTION_ARCHIVE,
                    NotificationActionReceiver.ACTION_DELETE,
                    NotificationActionReceiver.ACTION_INLINE_REPLY,
                    NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                    NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
                )

            for ((index, action) in actions.withIndex()) {
                val staleId = NotificationPolicy.EMAIL_ID_RANGE.first + 500 + index
                nm.notify(
                    staleId,
                    NotificationCompat
                        .Builder(app, NotificationHelper.CHANNEL_NEW_MAIL)
                        .setSmallIcon(R.drawable.ic_stat_puremail)
                        .setContentTitle("Stale $index")
                        .build(),
                )
                val intent =
                    Intent(app, NotificationActionReceiver::class.java).apply {
                        this.action = action
                        putExtra(NotificationHelper.EXTRA_EMAIL_ID, "email-$index")
                        putExtra(NotificationHelper.EXTRA_THREAD_ID, "th-$index")
                        putExtra(NotificationHelper.EXTRA_ACCOUNT_ID, "acc-1")
                        putExtra(NotificationHelper.EXTRA_STREAM_KEY, "list:ci.example.com")
                        putExtra(NotificationHelper.EXTRA_NOTIFICATION_ID, staleId)
                    }

                NotificationActionReceiver().onReceive(app, intent)

                assertNull("Expected stale notification $staleId to be cancelled for $action", shadowOf(nm).getNotification(staleId))
                val started = shadowOf(app).nextStartedActivity
                assertNotNull("Expected MainActivity fallback for $action", started)
                assertEquals(MainActivity::class.java.name, started.component?.className)
            }
        }

    @Test
    fun workerAppLockGuard_blocksAndCancelsWhenLockedOrUnloadedAndAllowsWhenUnlocked() =
        runTest {
            val emailActions =
                listOf(
                    NotificationActionReceiver.ACTION_MARK_READ,
                    NotificationActionReceiver.ACTION_ARCHIVE,
                    NotificationActionReceiver.ACTION_DELETE,
                    NotificationActionReceiver.ACTION_INLINE_REPLY,
                )
            val streamActions =
                listOf(
                    NotificationActionReceiver.ACTION_STREAM_TO_DIGEST,
                    NotificationActionReceiver.ACTION_STREAM_TO_SILENT,
                )

            val lockedRepo = InMemorySettingsRepository(UserSettings(appLockEnabled = true))
            val unloadedRepo = UnloadedSettingsRepository(UserSettings(appLockEnabled = false))
            val unlockedRepo = InMemorySettingsRepository(UserSettings(appLockEnabled = false))

            for (action in emailActions) {
                val inputData =
                    NotificationActionReceiver.buildWorkData(
                        action = action,
                        emailId = "email-1",
                        mailboxId = "mb-1",
                        notificationId = 100_123,
                        accountId = "acc-1",
                        threadId = "th-1",
                        senderEmail = "a@b.test",
                        senderName = "Alice",
                        subject = "Subj",
                        replyText = "Ok",
                    )

                val cancelledWhenLocked = mutableListOf<Int>()
                assertTrue(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = lockedRepo,
                        cancelNotification = { cancelledWhenLocked.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertEquals(listOf(100_123), cancelledWhenLocked)

                val cancelledWhenUnloaded = mutableListOf<Int>()
                assertTrue(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = unloadedRepo,
                        cancelNotification = { cancelledWhenUnloaded.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertEquals(listOf(100_123), cancelledWhenUnloaded)

                val cancelledWhenUnlocked = mutableListOf<Int>()
                assertFalse(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = unlockedRepo,
                        cancelNotification = { cancelledWhenUnlocked.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertTrue(cancelledWhenUnlocked.isEmpty())
            }

            for (action in streamActions) {
                val inputData =
                    NotificationActionReceiver.buildStreamModeWorkData(
                        action = action,
                        accountId = "acc-1",
                        streamKey = "list:ci.example.com",
                        notificationId = 200_123,
                    )

                val cancelledWhenLocked = mutableListOf<Int>()
                assertTrue(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = lockedRepo,
                        cancelNotification = { cancelledWhenLocked.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertEquals(listOf(200_123), cancelledWhenLocked)

                val cancelledWhenUnloaded = mutableListOf<Int>()
                assertTrue(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = unloadedRepo,
                        cancelNotification = { cancelledWhenUnloaded.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertEquals(listOf(200_123), cancelledWhenUnloaded)

                val cancelledWhenUnlocked = mutableListOf<Int>()
                assertFalse(
                    NotificationActionWorker.evaluateAppLockGuard(
                        action = action,
                        inputData = inputData,
                        settingsRepository = unlockedRepo,
                        cancelNotification = { cancelledWhenUnlocked.add(it) },
                        loadTimeoutMs = 10L,
                    ),
                )
                assertTrue(cancelledWhenUnlocked.isEmpty())
            }
        }
}
