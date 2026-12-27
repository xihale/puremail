package top.xihale.puremail.push

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationHelperRuntimeTest {
    private fun sampleAccount(
        id: String,
        email: String,
        displayName: String = "",
    ): Account =
        Account(
            id = id,
            email = email,
            displayName = displayName,
            username = email,
            color = 0xFF324D6AL,
            authentication = Authentication.PASSWORD,
            imap = ServerEndpoint(host = "imap.example.com", port = 993, security = Security.TLS),
            smtp = ServerEndpoint(host = "smtp.example.com", port = 465, security = Security.TLS),
        )

    @Test
    fun syncAccountChannels_removesLegacyCategoryChannelsAndDoesNotRecreateThem() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        // Initial registration with zero connected accounts registers legacy fallback channels.
        helper.ensureChannels()
        val initialIds = nm.notificationChannels.map { it.id }.toSet()
        assertTrue(NotificationHelper.CHANNEL_NEW_MAIL in initialIds)
        assertTrue(NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS.all { it in initialIds })

        // Syncing connected accounts creates per-account channels and removes legacy category channels.
        val work = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        helper.syncAccountChannels(listOf(work))

        val syncedIds = nm.notificationChannels.map { it.id }.toSet()
        assertTrue(NotificationHelper.CHANNEL_NEW_MAIL in syncedIds)
        assertTrue(NotificationHelper.CHANNEL_SEND_FAILURES in syncedIds)
        for (category in Category.entries) {
            assertTrue(NotificationHelper.channelIdForAccountCategory(work.id, category) in syncedIds)
        }
        for (legacyId in NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS) {
            assertFalse("Legacy channel $legacyId should be deleted", legacyId in syncedIds)
        }

        // Subsequent ensureChannels() calls must not re-register legacy category channels.
        helper.ensureChannels()
        val afterEnsureIds = nm.notificationChannels.map { it.id }.toSet()
        for (legacyId in NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS) {
            assertFalse("Legacy channel $legacyId should not be recreated", legacyId in afterEnsureIds)
        }
    }

    @Test
    fun notifyInlineReplyFailed_postsOnSendFailuresChannelWithHighPriority() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        helper.notifyInlineReplyFailed(
            emailId = "email-42",
            recipient = "alice@example.com",
            subject = "Quarterly Update",
            draftSaved = true,
        )

        val expectedId = NotificationHelper.notificationIdForEmail("inline_reply_failed:email-42")
        val posted = shadowOf(nm).getNotification(expectedId)
        assertNotNull(posted)
        assertEquals(NotificationHelper.CHANNEL_SEND_FAILURES, posted.channelId)
        @Suppress("DEPRECATION")
        assertEquals(NotificationCompat.PRIORITY_HIGH, posted.priority)
        assertEquals(NotificationCompat.CATEGORY_ERROR, posted.category)
    }

    @Test
    fun notifyActionFailed_postsRetryableAlertOnSendFailuresChannel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        val retryIntent =
            NotificationHelper.buildEmailActionRetryIntent(
                context = app,
                action = NotificationActionReceiver.ACTION_DELETE,
                emailId = "email-99",
                mailboxId = "mb-inbox",
                threadId = "th-99",
                accountId = "acc-1",
                subject = "Quarterly Report",
                notificationId = NotificationHelper.notificationIdForEmail("email-99"),
            )
        helper.notifyActionFailed(
            action = NotificationActionReceiver.ACTION_DELETE,
            targetId = "email-99",
            targetLabel = "Quarterly Report",
            retryIntent = retryIntent,
        )

        val expectedId = NotificationHelper.actionFailureNotificationId(NotificationActionReceiver.ACTION_DELETE, "email-99")
        val posted = shadowOf(nm).getNotification(expectedId)
        assertNotNull(posted)
        assertEquals(NotificationHelper.CHANNEL_SEND_FAILURES, posted.channelId)
        @Suppress("DEPRECATION")
        assertEquals(NotificationCompat.PRIORITY_HIGH, posted.priority)
        assertEquals(NotificationCompat.CATEGORY_ERROR, posted.category)
        assertNotNull(posted.contentIntent)
        assertEquals(1, posted.actions?.size ?: 0)
        val retryAction = posted.actions[0]
        val retryShadow = shadowOf(retryAction.actionIntent)
        assertEquals(NotificationActionReceiver.ACTION_DELETE, retryShadow.savedIntent.action)
        assertEquals("email-99", retryShadow.savedIntent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID))
        assertEquals("mb-inbox", retryShadow.savedIntent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID))
        assertEquals(expectedId, retryShadow.savedIntent.getIntExtra(NotificationHelper.EXTRA_FAILURE_NOTIFICATION_ID, -1))
    }

    @Test
    fun notifyActionFailed_omitsRetryActionWhenRetryIntentIsNull() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        helper.notifyActionFailed(
            action = NotificationActionReceiver.ACTION_ARCHIVE,
            targetId = "email-missing-mb",
            targetLabel = "Missing Mailbox Subject",
            retryIntent = null,
        )

        val expectedId =
            NotificationHelper.actionFailureNotificationId(
                NotificationActionReceiver.ACTION_ARCHIVE,
                "email-missing-mb",
            )
        val posted = shadowOf(nm).getNotification(expectedId)
        assertNotNull(posted)
        assertEquals(NotificationHelper.CHANNEL_SEND_FAILURES, posted.channelId)
        assertNotNull(posted.contentIntent)
        assertEquals(0, posted.actions?.size ?: 0)
    }

    @Test
    fun notifyActionFailed_skipsPostingWithoutNotificationPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        helper.notifyActionFailed(
            action = NotificationActionReceiver.ACTION_MARK_READ,
            targetId = "email-denied",
            targetLabel = "Blocked Alert",
            retryIntent = null,
        )

        val expectedId =
            NotificationHelper.actionFailureNotificationId(
                NotificationActionReceiver.ACTION_MARK_READ,
                "email-denied",
            )
        val posted = shadowOf(nm).getNotification(expectedId)
        assertEquals(null, posted)
    }
}
