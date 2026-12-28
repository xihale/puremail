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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DigestItem
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.SendingSignals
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

    private fun sampleMessage(
        id: String = "email-1",
        senderName: String = "Alice Secret",
        senderEmail: String = "alice@secret.test",
        subject: String = "Confidential Project Alpha",
        preview: String = "Your login verification code is 739104.",
    ): NewMessage =
        NewMessage(
            mailboxId = "mb-inbox",
            category = Category.PRIMARY,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = "acc-work",
                    from = listOf(Address(name = senderName, email = senderEmail)),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = preview,
                    receivedAt = 1_700_000_000_000.0,
                ),
            signals = SendingSignals(),
        )

    @Test
    fun postRoutedMessageNotification_redactsContentAndOmitsActionsWhenAppLockEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val account = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val otpMsg = sampleMessage(id = "email-otp-1")

        // App Lock enabled: no sender, subject, preview, OTP, account email, style, or actions.
        val lockedSettings =
            UserSettings(
                notificationsEnabled = true,
                notificationShowQuickActions = true,
                notificationPrivacyHideContent = false,
                appLockEnabled = true,
            )
        val promoted =
            helper.postRoutedMessageNotification(
                message = otpMsg,
                account = account,
                settings = lockedSettings,
                silent = false,
            )
        assertFalse(promoted)
        val notificationId = NotificationHelper.notificationIdForEmail(otpMsg.email.id)
        val lockedNotif = shadowOf(nm).getNotification(notificationId)
        assertNotNull(lockedNotif)
        assertEquals(app.getString(R.string.app_name), lockedNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(
            app.getString(R.string.notif_redacted_single),
            lockedNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertNull(lockedNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(lockedNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(0, lockedNotif.actions?.size ?: 0)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, lockedNotif.visibility)
        assertNotNull(lockedNotif.publicVersion)
        assertNotNull(lockedNotif.contentIntent)

        // App Lock disabled: sender, subject/OTP, subText, BigTextStyle, and quick actions are present.
        val unlockedSettings = lockedSettings.copy(appLockEnabled = false)
        helper.postRoutedMessageNotification(
            message = otpMsg,
            account = account,
            settings = unlockedSettings,
            silent = false,
        )
        val unlockedNotif = shadowOf(nm).getNotification(notificationId)
        assertNotNull(unlockedNotif)
        assertEquals("Alice Secret", unlockedNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue(
            unlockedNotif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
                .contains("739104"),
        )
        assertEquals("alex@acme.dev", unlockedNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        assertNotNull(unlockedNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertTrue((unlockedNotif.actions?.size ?: 0) > 0)
    }

    @Test
    fun postCoalescedStreamSummaryNotification_redactsContentAndOmitsActionsWhenAppLockEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val account = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val msg = sampleMessage(id = "email-burst-1", subject = "Deploy #42 failed")
        val summaryId = NotificationPolicy.streamSummaryNotificationId("acc-work", "list:ci.example.com")
        val decision =
            NotificationDecision.CoalesceSummary(
                streamKey = "list:ci.example.com",
                summaryNotificationId = summaryId,
                burstCount = 3,
                windowStartedAtMs = 1_000L,
                isInitialAlert = true,
                silent = false,
            )

        helper.postCoalescedStreamSummaryNotification(
            message = msg,
            account = account,
            settings = UserSettings(notificationsEnabled = true, notificationShowQuickActions = true, appLockEnabled = true),
            decision = decision,
            recentLines = listOf("Deploy #40", "Deploy #41", "Deploy #42 failed"),
        )

        val lockedNotif = shadowOf(nm).getNotification(summaryId)
        assertNotNull(lockedNotif)
        assertEquals(app.getString(R.string.app_name), lockedNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(
            app.resources.getQuantityString(R.plurals.notif_redacted_multiple, 3, 3),
            lockedNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertNull(lockedNotif.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES))
        assertNull(lockedNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(0, lockedNotif.actions?.size ?: 0)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, lockedNotif.visibility)
        assertNotNull(lockedNotif.publicVersion)
        assertNotNull(lockedNotif.contentIntent)
    }

    @Test
    fun postDigestSummaryNotification_redactsContentWhenAppLockEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val account = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val items =
            listOf(
                DigestItem(
                    streamKey = "list:news.example.com",
                    enqueuedAt = 1_700_000_000_000L,
                    scheduledFor = 1_700_000_000_000L,
                    message = sampleMessage(id = "d-1", subject = "Private Newsletter 1"),
                ),
                DigestItem(
                    streamKey = "list:news.example.com",
                    enqueuedAt = 1_700_000_000_000L,
                    scheduledFor = 1_700_000_000_000L,
                    message = sampleMessage(id = "d-2", subject = "Private Newsletter 2"),
                ),
            )

        helper.postDigestSummaryNotification(
            accountId = account.id,
            account = account,
            items = items,
            settings = UserSettings(notificationsEnabled = true, appLockEnabled = true),
        )

        val digestId = NotificationPolicy.digestNotificationId(account.id)
        val lockedNotif = shadowOf(nm).getNotification(digestId)
        assertNotNull(lockedNotif)
        assertEquals(app.getString(R.string.app_name), lockedNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(
            app.resources.getQuantityString(R.plurals.notif_redacted_multiple, 2, 2),
            lockedNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertNull(lockedNotif.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES))
        assertNull(lockedNotif.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, lockedNotif.visibility)
        assertNotNull(lockedNotif.publicVersion)
        assertNotNull(lockedNotif.contentIntent)
    }

    @Test
    fun failureNotifications_redactRecipientAndSubjectWhenRedactContentIsTrue() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)

        helper.notifyInlineReplyFailed(
            emailId = "email-redacted-reply",
            recipient = "ceo@secret.test",
            subject = "Board Minutes",
            draftSaved = true,
            redactContent = true,
        )
        val replyNotif = shadowOf(nm).getNotification(NotificationHelper.notificationIdForEmail("inline_reply_failed:email-redacted-reply"))
        assertNotNull(replyNotif)
        val replyText =
            replyNotif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse(replyText.contains("ceo@secret.test"))
        assertFalse(replyText.contains("Board Minutes"))
        assertNull(replyNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNotNull(replyNotif.publicVersion)

        val retryIntent =
            NotificationHelper.buildEmailActionRetryIntent(
                context = app,
                action = NotificationActionReceiver.ACTION_ARCHIVE,
                emailId = "email-redacted-action",
                mailboxId = "mb-1",
                threadId = "th-1",
                accountId = "acc-1",
                subject = "Payroll Sheet",
                notificationId = 100_001,
            )
        helper.notifyActionFailed(
            action = NotificationActionReceiver.ACTION_ARCHIVE,
            targetId = "email-redacted-action",
            targetLabel = "Payroll Sheet",
            retryIntent = retryIntent,
            redactContent = true,
        )
        val actionNotif =
            shadowOf(nm).getNotification(
                NotificationHelper.actionFailureNotificationId(NotificationActionReceiver.ACTION_ARCHIVE, "email-redacted-action"),
            )
        assertNotNull(actionNotif)
        val actionText =
            actionNotif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse(actionText.contains("Payroll Sheet"))
        assertEquals(0, actionNotif.actions?.size ?: 0)
        assertNotNull(actionNotif.publicVersion)

        helper.notifySendFailure(
            subject = "Merger Proposal",
            recipient = "counsel@secret.test",
            errorMessage = "SMTP 550 mailbox unavailable",
            failedCount = 1,
            redactContent = true,
        )
        val sendNotif = shadowOf(nm).getNotification(NotificationHelper.SEND_FAILURE_NOTIFICATION_ID)
        assertNotNull(sendNotif)
        val sendText =
            sendNotif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse(sendText.contains("Merger Proposal"))
        assertFalse(sendText.contains("counsel@secret.test"))
        assertFalse(sendText.contains("SMTP 550"))
        assertNull(sendNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNotNull(sendNotif.publicVersion)
    }

    @Test
    fun cancelAllMailNotifications_clearsMailAlertsWhilePreservingPushServiceNotification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        val helper = NotificationHelper(app)
        val account = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")

        helper.ensureChannels()
        val pushServiceNotification =
            NotificationCompat
                .Builder(app, NotificationHelper.CHANNEL_PUSH_SERVICE)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle("PureMail Sync")
                .build()
        nm.notify(PushService.FOREGROUND_NOTIFICATION_ID, pushServiceNotification)

        val msg = sampleMessage(id = "email-clear-1")
        helper.postRoutedMessageNotification(
            message = msg,
            account = account,
            settings = UserSettings(notificationsEnabled = true, appLockEnabled = false),
            silent = false,
        )
        helper.notifySendFailure(
            subject = "Pending",
            recipient = "bob@example.com",
            errorMessage = "Network",
            redactContent = false,
        )

        val emailNotifId = NotificationHelper.notificationIdForEmail(msg.email.id)
        assertNotNull(shadowOf(nm).getNotification(emailNotifId))
        assertNotNull(shadowOf(nm).getNotification(NotificationHelper.SEND_FAILURE_NOTIFICATION_ID))
        assertNotNull(shadowOf(nm).getNotification(PushService.FOREGROUND_NOTIFICATION_ID))

        helper.cancelAllMailNotifications()

        assertNull(shadowOf(nm).getNotification(emailNotifId))
        assertNull(shadowOf(nm).getNotification(NotificationHelper.SEND_FAILURE_NOTIFICATION_ID))
        assertNotNull(shadowOf(nm).getNotification(PushService.FOREGROUND_NOTIFICATION_ID))
    }
}
