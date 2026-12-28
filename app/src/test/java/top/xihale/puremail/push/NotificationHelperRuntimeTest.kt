package top.xihale.puremail.push

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.UserSettings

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
        assertTrue(NotificationHelper.CHANNEL_REMINDERS in syncedIds)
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

    @Test
    fun postReminderNotification_buildsDistinctSnoozeAndFollowUpNotificationsOnRemindersChannel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val account = sampleAccount(id = "acc-1", email = "alex@acme.dev", displayName = "Work")
        val settings = UserSettings(notificationsEnabled = true, notificationPrivacyHideContent = false)

        val snoozeReminder =
            DueReminder(
                emailId = "email-10",
                threadId = "thread-10",
                accountId = "acc-1",
                mailboxId = "mb-inbox",
                kind = ReminderKind.SNOOZE,
                sender = "Bob",
                subject = "Q4 Planning",
                snippet = "Let's finalize the roadmap.",
                remindAt = 1_700_000_000_000L,
            )
        val followUpReminder =
            DueReminder(
                emailId = "email-20",
                threadId = "thread-20",
                accountId = "acc-1",
                mailboxId = "mb-inbox",
                kind = ReminderKind.FOLLOW_UP,
                sender = "Alice",
                subject = "Contract Draft",
                snippet = "Checking in on signatures.",
                remindAt = 1_700_000_050_000L,
            )

        assertTrue(helper.postReminderNotification(snoozeReminder, account, settings))
        assertTrue(helper.postReminderNotification(followUpReminder, account, settings))

        val snoozeId = NotificationHelper.notificationIdForReminder("thread-10")
        val followUpId = NotificationHelper.notificationIdForReminder("thread-20")
        assertTrue(snoozeId in NotificationPolicy.REMINDER_ID_RANGE)
        assertTrue(followUpId in NotificationPolicy.REMINDER_ID_RANGE)

        val snoozeNotif = shadowOf(nm).getNotification(snoozeId)
        val followUpNotif = shadowOf(nm).getNotification(followUpId)
        assertNotNull(snoozeNotif)
        assertNotNull(followUpNotif)

        assertEquals(NotificationHelper.CHANNEL_REMINDERS, snoozeNotif.channelId)
        assertEquals(NotificationHelper.CHANNEL_REMINDERS, followUpNotif.channelId)
        assertEquals(NotificationCompat.CATEGORY_REMINDER, snoozeNotif.category)
        assertEquals(NotificationCompat.CATEGORY_REMINDER, followUpNotif.category)

        val snoozeTitle = snoozeNotif.extras.getString(Notification.EXTRA_TITLE)
        val followUpTitle = followUpNotif.extras.getString(Notification.EXTRA_TITLE)
        assertNotNull(snoozeTitle)
        assertNotNull(followUpTitle)
        assertNotEquals(snoozeTitle, followUpTitle)
        assertTrue(snoozeTitle!!.contains("Bob"))
        assertTrue(followUpTitle!!.contains("Alice"))

        val tapIntent = shadowOf(snoozeNotif.contentIntent).savedIntent
        assertEquals(NotificationHelper.ACTION_OPEN_THREAD, tapIntent.action)
        assertEquals("thread-10", tapIntent.getStringExtra(NotificationHelper.EXTRA_THREAD_ID))
        assertEquals("mb-inbox", tapIntent.getStringExtra(NotificationHelper.EXTRA_MAILBOX_ID))
        assertEquals("email-10", tapIntent.getStringExtra(NotificationHelper.EXTRA_EMAIL_ID))
        assertEquals("acc-1", tapIntent.getStringExtra(NotificationHelper.EXTRA_ACCOUNT_ID))
    }

    @Test
    fun postReminderNotification_respectsPrivacyRedactionAndDisabledSetting() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val reminder =
            DueReminder(
                emailId = "email-30",
                threadId = "thread-30",
                accountId = "acc-1",
                mailboxId = "mb-inbox",
                kind = ReminderKind.SNOOZE,
                sender = "Secret Sender",
                subject = "Confidential",
                snippet = "Top secret snippet",
                remindAt = 1_700_000_000_000L,
            )

        assertFalse(
            helper.postReminderNotification(
                reminder = reminder,
                account = null,
                settings = UserSettings(notificationsEnabled = false),
            ),
        )
        val notificationId = NotificationHelper.notificationIdForReminder("thread-30")
        assertEquals(null, shadowOf(nm).getNotification(notificationId))

        assertTrue(
            helper.postReminderNotification(
                reminder = reminder,
                account = null,
                settings = UserSettings(notificationsEnabled = true, notificationPrivacyHideContent = true),
            ),
        )
        val posted = shadowOf(nm).getNotification(notificationId)
        assertNotNull(posted)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, posted.visibility)
        assertNotNull(posted.publicVersion)
        assertEquals(NotificationHelper.CHANNEL_REMINDERS, posted.publicVersion.channelId)
    }
}
