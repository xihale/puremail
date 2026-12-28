package top.xihale.puremail.push

import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.SendingSignals
import top.xihale.puremail.core.ServerEndpoint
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
    fun computeAccountChannelSyncPlan_createsGroupAndFourCategoryChannelsPerAccount() {
        val work = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val personal = sampleAccount(id = "acc-personal", email = "alex@gmail.com", displayName = "   ")

        val plan = NotificationHelper.computeAccountChannelSyncPlan(listOf(work, personal))

        assertEquals(2, plan.groupsToUpsert.size)
        assertEquals(
            NotificationHelper.Companion.AccountChannelGroupSpec(
                id = NotificationHelper.accountChannelGroupId("acc-work"),
                name = "Work",
            ),
            plan.groupsToUpsert[0],
        )
        assertEquals(
            NotificationHelper.Companion.AccountChannelGroupSpec(
                id = NotificationHelper.accountChannelGroupId("acc-personal"),
                name = "alex@gmail.com",
            ),
            plan.groupsToUpsert[1],
        )

        assertEquals(8, plan.channelsToUpsert.size)
        val workChannels = plan.channelsToUpsert.filter { it.groupId == NotificationHelper.accountChannelGroupId("acc-work") }
        assertEquals(4, workChannels.size)
        val byCategory = workChannels.associateBy { it.category }
        assertEquals(NotificationManager.IMPORTANCE_HIGH, byCategory.getValue(Category.PRIMARY).importance)
        assertTrue(byCategory.getValue(Category.PRIMARY).showBadge)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, byCategory.getValue(Category.TRANSACTIONS).importance)
        assertTrue(byCategory.getValue(Category.TRANSACTIONS).showBadge)
        assertEquals(NotificationManager.IMPORTANCE_LOW, byCategory.getValue(Category.UPDATES).importance)
        assertTrue(byCategory.getValue(Category.UPDATES).showBadge)
        assertEquals(NotificationManager.IMPORTANCE_LOW, byCategory.getValue(Category.PROMOTIONS).importance)
        assertFalse(byCategory.getValue(Category.PROMOTIONS).showBadge)
    }

    @Test
    fun computeAccountChannelSyncPlan_preservesChannelIdsOnRenameAndDeletesOrphansOnRemoval() {
        val workOriginal = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val workRenamed = workOriginal.copy(displayName = "Acme Corp")
        val removedId = "acc-old"

        val existingGroups =
            setOf(
                NotificationHelper.accountChannelGroupId(workOriginal.id),
                NotificationHelper.accountChannelGroupId(removedId),
                "unrelated-group",
            )
        val existingChannels =
            setOf(
                NotificationHelper.CHANNEL_NEW_MAIL,
                NotificationHelper.CHANNEL_NEW_MAIL_PRIMARY,
                NotificationHelper.CHANNEL_DIGEST,
                NotificationHelper.channelIdForAccountCategory(workOriginal.id, Category.PRIMARY),
                NotificationHelper.channelIdForAccountCategory(removedId, Category.PRIMARY),
                NotificationHelper.channelIdForAccountCategory(removedId, Category.TRANSACTIONS),
                NotificationHelper.channelIdForAccountCategory(removedId, Category.UPDATES),
                NotificationHelper.channelIdForAccountCategory(removedId, Category.PROMOTIONS),
            )

        val plan =
            NotificationHelper.computeAccountChannelSyncPlan(
                accounts = listOf(workRenamed),
                existingGroupIds = existingGroups,
                existingChannelIds = existingChannels,
            )

        assertEquals(
            listOf(NotificationHelper.Companion.AccountChannelGroupSpec("account-group:acc-work", "Acme Corp")),
            plan.groupsToUpsert,
        )
        assertEquals(
            NotificationHelper.channelIdForAccountCategory(workOriginal.id, Category.PRIMARY),
            plan.channelsToUpsert.first { it.category == Category.PRIMARY }.id,
        )
        assertEquals(
            (
                Category.entries.map { NotificationHelper.channelIdForAccountCategory(removedId, it) } +
                    NotificationHelper.CHANNEL_NEW_MAIL_PRIMARY
            ).sorted(),
            plan.channelIdsToDelete,
        )
        assertEquals(listOf(NotificationHelper.accountChannelGroupId(removedId)), plan.groupIdsToDelete)
    }

    @Test
    fun computeAccountChannelSyncPlan_deletesAllLegacyCategoryChannelsWhenAccountsConnected() {
        val work = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")
        val existingChannels =
            NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS +
                setOf(
                    NotificationHelper.CHANNEL_NEW_MAIL,
                    NotificationHelper.CHANNEL_SEND_FAILURES,
                    NotificationHelper.CHANNEL_DIGEST,
                    NotificationHelper.channelIdForAccountCategory(work.id, Category.PRIMARY),
                )

        val plan =
            NotificationHelper.computeAccountChannelSyncPlan(
                accounts = listOf(work),
                existingChannelIds = existingChannels,
            )

        assertEquals(NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS.sorted(), plan.channelIdsToDelete)
        assertFalse(NotificationHelper.CHANNEL_NEW_MAIL in plan.channelIdsToDelete)
        assertFalse(NotificationHelper.CHANNEL_SEND_FAILURES in plan.channelIdsToDelete)
        assertFalse(NotificationHelper.channelIdForAccountCategory(work.id, Category.PRIMARY) in plan.channelIdsToDelete)
    }

    @Test
    fun computeAccountChannelSyncPlan_preservesLegacyCategoryChannelsWhenNoAccountsConnected() {
        val existingChannels =
            NotificationHelper.LEGACY_CATEGORY_CHANNEL_IDS +
                setOf(
                    NotificationHelper.CHANNEL_NEW_MAIL,
                    NotificationHelper.channelIdForAccountCategory("acc-removed", Category.PRIMARY),
                )

        val plan =
            NotificationHelper.computeAccountChannelSyncPlan(
                accounts = emptyList(),
                existingChannelIds = existingChannels,
            )

        assertEquals(
            listOf(NotificationHelper.channelIdForAccountCategory("acc-removed", Category.PRIMARY)),
            plan.channelIdsToDelete,
        )
    }

    @Test
    fun buildInlineReplyFailureNotificationConfig_usesSendFailuresChannelAndHighPriority() {
        val config = NotificationHelper.buildInlineReplyFailureNotificationConfig()

        assertEquals(NotificationHelper.CHANNEL_SEND_FAILURES, config.channelId)
        assertEquals(NotificationCompat.PRIORITY_HIGH, config.priority)
        assertEquals(NotificationCompat.CATEGORY_ERROR, config.category)
    }

    @Test
    fun channelRouting_usesPerAccountChannelsAndFallsBackToGlobalWhenAccountMissing() {
        val work = sampleAccount(id = "acc-work", email = "alex@acme.dev", displayName = "Work")

        assertEquals(
            NotificationHelper.channelIdForAccountCategory("acc-work", Category.PRIMARY),
            NotificationHelper.resolveMessageChannelId(category = Category.PRIMARY, account = work),
        )
        assertEquals(
            NotificationHelper.CHANNEL_NEW_MAIL_TRANSACTIONS,
            NotificationHelper.resolveMessageChannelId(category = Category.TRANSACTIONS, account = null),
        )
        assertEquals(
            NotificationHelper.CHANNEL_OTP_LIVE_UPDATES,
            NotificationHelper.resolveMessageChannelId(
                category = Category.PRIMARY,
                account = work,
                promoteOtpLiveUpdate = true,
            ),
        )
        assertEquals(
            NotificationHelper.CHANNEL_PICKUP_LIVE_UPDATES,
            NotificationHelper.resolveMessageChannelId(
                category = Category.UPDATES,
                account = work,
                promotePickupLiveUpdate = true,
            ),
        )
        assertEquals(
            NotificationHelper.CHANNEL_SCHEDULE_LIVE_UPDATES,
            NotificationHelper.resolveMessageChannelId(
                category = Category.PRIMARY,
                account = work,
                promoteScheduleLiveUpdate = true,
            ),
        )
        assertEquals(
            NotificationHelper.channelIdForAccountCategory("acc-work", Category.UPDATES),
            NotificationHelper.resolveAccountCategoryChannelId(account = work, category = Category.UPDATES),
        )
        assertEquals(
            NotificationHelper.CHANNEL_NEW_MAIL_PROMOTIONS,
            NotificationHelper.resolveAccountCategoryChannelId(account = null, category = Category.PROMOTIONS),
        )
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

    @Test
    fun buildCoalescedStreamConfig_omitsQuickActionsWhenAppLockEnabled() {
        val msg = sampleMessage(category = Category.UPDATES)
        val summaryId = NotificationPolicy.STREAM_DIGEST_ID_RANGE.first + 55
        val decision =
            NotificationDecision.CoalesceSummary(
                streamKey = "list:ci.example.com",
                summaryNotificationId = summaryId,
                burstCount = 3,
                windowStartedAtMs = 1_000L,
                isInitialAlert = false,
                silent = true,
            )

        val locked =
            NotificationHelper.buildCoalescedStreamConfig(
                message = msg,
                settings = UserSettings(notificationShowQuickActions = true, appLockEnabled = true),
                decision = decision,
            )
        assertFalse(locked.includeQuickActions)
        assertNull(locked.moveToDigestRequestCode)
        assertNull(locked.silenceStreamRequestCode)
    }

    @Test
    fun isMailContentNotification_excludesSystemServiceIdsAndIncludesMailBands() {
        assertFalse(NotificationHelper.isMailContentNotification(PushService.FOREGROUND_NOTIFICATION_ID, null))
        assertFalse(NotificationHelper.isMailContentNotification(PushService.STOPPED_NOTIFICATION_ID, null))
        assertTrue(NotificationHelper.isMailContentNotification(NotificationHelper.notificationIdForEmail("e-1"), null))
        assertTrue(NotificationHelper.isMailContentNotification(NotificationPolicy.digestNotificationId("acc-1"), null))
        assertTrue(NotificationHelper.isMailContentNotification(NotificationHelper.OTP_LIVE_UPDATE_NOTIFICATION_ID, null))
        assertTrue(NotificationHelper.isMailContentNotification(NotificationHelper.SEND_FAILURE_NOTIFICATION_ID, null))
        assertTrue(NotificationHelper.isMailContentNotification(999_999, NotificationHelper.GROUP_NEW_MAIL))
    }
}
