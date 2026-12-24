package top.xihale.puremail.push

import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.SendingSignals
import top.xihale.puremail.data.NotificationTriageAction
import top.xihale.puremail.data.UserSettings

class NotificationHelperTest {
    private fun sampleMessage(
        id: String = "101",
        category: Category = Category.PRIMARY,
        subject: String = "Hello",
    ): NewMessage =
        NewMessage(
            mailboxId = "mb-1",
            category = category,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = "acc-1",
                    from = listOf(Address(name = "Sender", email = "sender@example.com")),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = "Preview text",
                    receivedAt = 1_700_000_000_000.0,
                ),
            signals = SendingSignals(automated = true),
        )

    @Test
    fun buildMessageAlertConfig_usesGroupAlertChildrenAndOnlyAlertOnce() {
        val primaryMsg = sampleMessage(category = Category.PRIMARY)
        val settings = UserSettings(silentNotificationCategories = setOf(Category.PROMOTIONS))

        val audible =
            NotificationHelper.buildMessageAlertConfig(
                message = primaryMsg,
                settings = settings,
                silent = false,
            )
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, audible.groupAlertBehavior)
        assertTrue(audible.onlyAlertOnce)
        assertFalse(audible.silent)

        val quiet =
            NotificationHelper.buildMessageAlertConfig(
                message = primaryMsg,
                settings = settings,
                silent = true,
            )
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, quiet.groupAlertBehavior)
        assertTrue(quiet.onlyAlertOnce)
        assertTrue(quiet.silent)

        val categorySilenced =
            NotificationHelper.buildMessageAlertConfig(
                message = sampleMessage(category = Category.PROMOTIONS),
                settings = settings,
                silent = false,
            )
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, categorySilenced.groupAlertBehavior)
        assertTrue(categorySilenced.silent)
    }

    @Test
    fun buildCoalescedStreamConfig_alertsOnInitialBurstAndSilencesFollowUps() {
        val msg = sampleMessage(category = Category.UPDATES, subject = "CI #1")
        val settings =
            UserSettings(
                notificationShowQuickActions = true,
                silentNotificationCategories = emptySet(),
            )
        val summaryId = NotificationPolicy.streamSummaryNotificationId("acc-1", "list:ci.example.com")

        val initial =
            NotificationHelper.buildCoalescedStreamConfig(
                message = msg,
                settings = settings,
                decision =
                    NotificationDecision.CoalesceSummary(
                        streamKey = "list:ci.example.com",
                        summaryNotificationId = summaryId,
                        burstCount = 1,
                        windowStartedAtMs = 10_000L,
                        isInitialAlert = true,
                        silent = false,
                    ),
            )
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, initial.groupAlertBehavior)
        assertFalse(initial.onlyAlertOnce)
        assertFalse(initial.silent)

        val followUp =
            NotificationHelper.buildCoalescedStreamConfig(
                message = msg,
                settings = settings,
                decision =
                    NotificationDecision.CoalesceSummary(
                        streamKey = "list:ci.example.com",
                        summaryNotificationId = summaryId,
                        burstCount = 2,
                        windowStartedAtMs = 10_000L,
                        isInitialAlert = false,
                        silent = true,
                    ),
            )
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, followUp.groupAlertBehavior)
        assertTrue(followUp.onlyAlertOnce)
        assertTrue(followUp.silent)
    }

    @Test
    fun buildCoalescedStreamConfig_allocatesCollisionFreeRequestCodesAcrossAdjacentIds() {
        val msg = sampleMessage(category = Category.UPDATES)
        val settings = UserSettings(notificationShowQuickActions = true)
        val seenCodes = HashSet<Int>()

        for (summaryId in NotificationPolicy.STREAM_DIGEST_ID_RANGE.first until (NotificationPolicy.STREAM_DIGEST_ID_RANGE.first + 100)) {
            val config =
                NotificationHelper.buildCoalescedStreamConfig(
                    message = msg,
                    settings = settings,
                    decision =
                        NotificationDecision.CoalesceSummary(
                            streamKey = "stream:$summaryId",
                            summaryNotificationId = summaryId,
                            burstCount = 2,
                            windowStartedAtMs = 1_000L,
                            isInitialAlert = false,
                            silent = true,
                        ),
                )
            assertEquals(
                NotificationPolicy.pendingIntentRequestCode(summaryId, NotificationPolicy.ACTION_SLOT_OPEN),
                config.openRequestCode,
            )
            assertEquals(
                NotificationPolicy.pendingIntentRequestCode(summaryId, NotificationPolicy.ACTION_SLOT_STREAM_TO_DIGEST),
                config.moveToDigestRequestCode,
            )
            assertEquals(
                NotificationPolicy.pendingIntentRequestCode(summaryId, NotificationPolicy.ACTION_SLOT_STREAM_TO_SILENT),
                config.silenceStreamRequestCode,
            )
            assertTrue("Duplicate open request code for $summaryId", seenCodes.add(config.openRequestCode))
            assertTrue(
                "Duplicate digest request code for $summaryId",
                seenCodes.add(requireNotNull(config.moveToDigestRequestCode)),
            )
            assertTrue(
                "Duplicate silent request code for $summaryId",
                seenCodes.add(requireNotNull(config.silenceStreamRequestCode)),
            )
        }
    }

    @Test
    fun buildCoalescedStreamConfig_omitsQuickActionsWhenDisabled() {
        val msg = sampleMessage(category = Category.UPDATES)
        val summaryId = NotificationPolicy.STREAM_DIGEST_ID_RANGE.first + 42
        val decision =
            NotificationDecision.CoalesceSummary(
                streamKey = "list:ci.example.com",
                summaryNotificationId = summaryId,
                burstCount = 2,
                windowStartedAtMs = 1_000L,
                isInitialAlert = false,
                silent = true,
            )

        val disabled =
            NotificationHelper.buildCoalescedStreamConfig(
                message = msg,
                settings = UserSettings(notificationShowQuickActions = false),
                decision = decision,
            )
        assertFalse(disabled.includeQuickActions)
        assertNull(disabled.moveToDigestRequestCode)
        assertNull(disabled.silenceStreamRequestCode)

        val enabled =
            NotificationHelper.buildCoalescedStreamConfig(
                message = msg,
                settings = UserSettings(notificationShowQuickActions = true),
                decision = decision,
            )
        assertTrue(enabled.includeQuickActions)
        assertNotNull(enabled.moveToDigestRequestCode)
        assertNotNull(enabled.silenceStreamRequestCode)
    }

    @Test
    fun resolveCancellationTargets_includesEmailLiveUpdateAndStreamDigestIds() {
        val validStreamId = NotificationPolicy.STREAM_DIGEST_ID_RANGE.first + 17
        val outOfRangeStreamId = 999
        val targets =
            NotificationHelper.resolveCancellationTargets(
                emailIds = listOf("email-1", "email-2"),
                streamNotificationIds = listOf(validStreamId, outOfRangeStreamId),
                activeOtpEmailId = "email-1",
                activePickupEmailId = "email-3",
                activeScheduleEmailId = "email-2",
            )

        assertTrue(NotificationHelper.notificationIdForEmail("email-1") in targets)
        assertTrue(NotificationHelper.notificationIdForEmail("email-2") in targets)
        assertTrue(NotificationHelper.OTP_LIVE_UPDATE_NOTIFICATION_ID in targets)
        assertTrue(NotificationHelper.SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID in targets)
        assertFalse(NotificationHelper.PICKUP_LIVE_UPDATE_NOTIFICATION_ID in targets)
        assertTrue(validStreamId in targets)
        assertFalse(outOfRangeStreamId in targets)
    }

    @Test
    fun resolveTriageQuickAction_selectsArchiveOrDeleteFromUserSettings() {
        val defaultConfig = NotificationHelper.resolveTriageQuickAction(UserSettings())
        assertEquals(NotificationActionReceiver.ACTION_ARCHIVE, defaultConfig.broadcastAction)
        assertEquals(NotificationPolicy.ACTION_SLOT_ARCHIVE, defaultConfig.actionSlot)
        assertEquals(R.string.action_archive, defaultConfig.labelResId)

        val deleteConfig =
            NotificationHelper.resolveTriageQuickAction(
                UserSettings(notificationPrimaryAction = NotificationTriageAction.DELETE),
            )
        assertEquals(NotificationActionReceiver.ACTION_DELETE, deleteConfig.broadcastAction)
        assertEquals(NotificationPolicy.ACTION_SLOT_DELETE, deleteConfig.actionSlot)
        assertEquals(R.string.action_delete, deleteConfig.labelResId)
    }

    @Test
    fun digestOpenRequestCode_usesActionSlotOpenScheme() {
        val digestId = NotificationPolicy.digestNotificationId("acc-1")
        val requestCode = NotificationHelper.digestOpenRequestCode(digestId)
        assertEquals(
            NotificationPolicy.pendingIntentRequestCode(digestId, NotificationPolicy.ACTION_SLOT_OPEN),
            requestCode,
        )
        assertTrue(requestCode != digestId)
    }
}
