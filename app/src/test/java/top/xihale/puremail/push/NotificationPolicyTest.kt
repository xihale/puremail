package top.xihale.puremail.push

import top.xihale.puremail.core.BurstStreamSummary
import top.xihale.puremail.core.BypassSignals
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.data.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyTest {

    @Test
    fun quietHoursOvernightSpan() {
        // 22:00 to 07:00
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 21, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 22, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 23, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 0, startHour = 22, endHour = 7))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 6, startHour = 22, endHour = 7))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 7, startHour = 22, endHour = 7))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 14, startHour = 22, endHour = 7))
    }

    @Test
    fun quietHoursDaytimeSpanAndEqualBounds() {
        // 09:00 to 17:00
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 8, startHour = 9, endHour = 17))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 9, startHour = 9, endHour = 17))
        assertTrue(NotificationPolicy.isWithinQuietHours(hour = 16, startHour = 9, endHour = 17))
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 17, startHour = 9, endHour = 17))

        // Equal start and end -> disabled / empty
        assertFalse(NotificationPolicy.isWithinQuietHours(hour = 22, startHour = 22, endHour = 22))
    }

    @Test
    fun isSilentNowRespectsToggle() {
        val disabled = UserSettings(
            notificationQuietHoursEnabled = false,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
        )
        assertFalse(NotificationPolicy.isSilentNow(disabled, currentHour = 23))

        val enabled = disabled.copy(notificationQuietHoursEnabled = true)
        assertTrue(NotificationPolicy.isSilentNow(enabled, currentHour = 23))
        assertFalse(NotificationPolicy.isSilentNow(enabled, currentHour = 12))
    }

    @Test
    fun shouldNotifyAccountFiltersMasterSilencedAndCategory() {
        val base = UserSettings(
            notificationsEnabled = true,
            silencedAccountIds = setOf("acc-muted"),
            notificationCategories = setOf(Category.PRIMARY, Category.TRANSACTIONS),
        )

        assertTrue(NotificationPolicy.shouldNotifyAccount("acc-1", Category.PRIMARY, base))
        assertFalse(NotificationPolicy.shouldNotifyAccount("acc-muted", Category.PRIMARY, base))
        assertFalse(NotificationPolicy.shouldNotifyAccount("acc-1", Category.PROMOTIONS, base))
        assertFalse(
            NotificationPolicy.shouldNotifyAccount(
                "acc-1",
                Category.PRIMARY,
                base.copy(notificationsEnabled = false),
            ),
        )
    }

    @Test
    fun shouldNotifyAccountBypassesCategorySuppressionForActiveBypassSignals() {
        val base = UserSettings(
            notificationsEnabled = true,
            silencedAccountIds = setOf("acc-muted"),
            notificationCategories = setOf(Category.PRIMARY),
        )
        val signals = listOf(
            BypassSignals(otpCode = true),
            BypassSignals(securityAlert = true),
            BypassSignals(hasCalendar = true),
            BypassSignals(humanCorrespondent = true),
            BypassSignals(userRepliedOrStarred = true),
        )

        for (bypass in signals) {
            assertTrue(
                "Expected bypass $bypass to notify for excluded category",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-1",
                    category = Category.PROMOTIONS,
                    settings = base,
                    bypassSignals = bypass,
                ),
            )
            assertFalse(
                "Expected global mute to override bypass $bypass",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-1",
                    category = Category.UPDATES,
                    settings = base.copy(notificationsEnabled = false),
                    bypassSignals = bypass,
                ),
            )
            assertFalse(
                "Expected silenced account to override bypass $bypass",
                NotificationPolicy.shouldNotifyAccount(
                    accountId = "acc-muted",
                    category = Category.UPDATES,
                    settings = base,
                    bypassSignals = bypass,
                ),
            )
        }
    }

    @Test
    fun redactedTextAndGroupKeys() {
        assertEquals("PureMail", NotificationPolicy.redactedTitle())
        assertEquals("New email", NotificationPolicy.redactedText(1))
        assertEquals("4 new emails", NotificationPolicy.redactedText(4))

        assertEquals(
            "puremail_acc_acc1",
            NotificationPolicy.groupKeyForAccount("acc1", groupByAccount = true),
        )
        assertEquals(
            NotificationHelper.GROUP_NEW_MAIL,
            NotificationPolicy.groupKeyForAccount("acc1", groupByAccount = false),
        )
        assertEquals("07:00", NotificationPolicy.formatHour(7))
        assertEquals("22:00", NotificationPolicy.formatHour(22))
    }

    @Test
    fun notificationIdBandsArePairwiseDisjointAndContainFixedIds() {
        val bands = listOf(
            "system_service" to NotificationPolicy.SYSTEM_SERVICE_ID_RANGE,
            "global_summary" to NotificationPolicy.GLOBAL_SUMMARY_ID_RANGE,
            "live_update" to NotificationPolicy.LIVE_UPDATE_ID_RANGE,
            "account_summary" to NotificationPolicy.ACCOUNT_SUMMARY_ID_RANGE,
            "email" to NotificationPolicy.EMAIL_ID_RANGE,
            "stream_digest" to NotificationPolicy.STREAM_DIGEST_ID_RANGE,
            "reminder" to NotificationPolicy.REMINDER_ID_RANGE,
        )

        for (i in bands.indices) {
            val (nameA, rangeA) = bands[i]
            assertTrue("$nameA band must be non-empty and positive", rangeA.first > 0 && rangeA.first <= rangeA.last)
            for (j in i + 1 until bands.size) {
                val (nameB, rangeB) = bands[j]
                val overlaps = rangeA.first <= rangeB.last && rangeB.first <= rangeA.last
                assertFalse("Bands $nameA ($rangeA) and $nameB ($rangeB) must be disjoint", overlaps)
            }
        }

        // Existing fixed IDs stay within their declared bands
        assertTrue(PushService.FOREGROUND_NOTIFICATION_ID in NotificationPolicy.SYSTEM_SERVICE_ID_RANGE)
        assertTrue(PushService.STOPPED_NOTIFICATION_ID in NotificationPolicy.SYSTEM_SERVICE_ID_RANGE)
        assertTrue(NotificationHelper.SUMMARY_NOTIFICATION_ID in NotificationPolicy.GLOBAL_SUMMARY_ID_RANGE)
        assertTrue(NotificationHelper.OTP_LIVE_UPDATE_NOTIFICATION_ID in NotificationPolicy.LIVE_UPDATE_ID_RANGE)
        assertTrue(NotificationHelper.REMINDER_LIVE_UPDATE_NOTIFICATION_ID in NotificationPolicy.LIVE_UPDATE_ID_RANGE)
        assertTrue(NotificationHelper.PICKUP_LIVE_UPDATE_NOTIFICATION_ID in NotificationPolicy.LIVE_UPDATE_ID_RANGE)
        assertTrue(NotificationHelper.SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID in NotificationPolicy.LIVE_UPDATE_ID_RANGE)
        assertTrue(NotificationHelper.PROGRESS_LIVE_UPDATE_NOTIFICATION_ID in NotificationPolicy.LIVE_UPDATE_ID_RANGE)
    }

    @Test
    fun idAllocatorsStayWithinBandsAcrossAdversarialInputsIncludingMinValueHash() {
        // Known Java/Kotlin strings whose String.hashCode() == Int.MIN_VALUE
        val minValueHashInputs = listOf("polygenelubricants", "GydZG_", "DESIGNING WORKHOUSES")
        minValueHashInputs.forEach { input ->
            assertEquals("Expected Int.MIN_VALUE hashCode for $input", Int.MIN_VALUE, input.hashCode())
        }

        val adversarialInputs = minValueHashInputs + listOf(
            "",
            " ",
            "a",
            "0",
            "-1",
            "acc-1",
            "email-1",
            "thread-1",
            "stream-1",
            "🎉📧🔥",
            "a".repeat(10_000),
            "\u0000\uFFFF",
        ) + (0..500).map { "item-$it-${it * 31}" }

        for (input in adversarialInputs) {
            val accountSummaryId = NotificationPolicy.summaryNotificationIdForAccount(input, groupByAccount = true)
            assertTrue(
                "Account summary ID $accountSummaryId out of range for '$input'",
                accountSummaryId in NotificationPolicy.ACCOUNT_SUMMARY_ID_RANGE,
            )

            assertEquals(
                NotificationHelper.SUMMARY_NOTIFICATION_ID,
                NotificationPolicy.summaryNotificationIdForAccount(input, groupByAccount = false),
            )

            val emailId = NotificationPolicy.notificationIdForEmail(input)
            assertTrue(
                "Email ID $emailId out of range for '$input'",
                emailId in NotificationPolicy.EMAIL_ID_RANGE,
            )
            assertEquals(emailId, NotificationHelper.notificationIdForEmail(input))

            val streamId = NotificationPolicy.notificationIdForStream(input)
            assertTrue(
                "Stream ID $streamId out of range for '$input'",
                streamId in NotificationPolicy.STREAM_DIGEST_ID_RANGE,
            )

            val reminderId = NotificationPolicy.notificationIdForReminder(input)
            assertTrue(
                "Reminder ID $reminderId out of range for '$input'",
                reminderId in NotificationPolicy.REMINDER_ID_RANGE,
            )
            assertEquals(reminderId, NotificationHelper.notificationIdForReminder(input))
        }
    }

    @Test
    fun pendingIntentRequestCodesAreUniqueAndPositiveForAdjacentIdsAndAllSlots() {
        val sampleIds = listOf(
            NotificationPolicy.SYSTEM_SERVICE_ID_RANGE.first,
            NotificationPolicy.SYSTEM_SERVICE_ID_RANGE.first + 1,
            NotificationPolicy.GLOBAL_SUMMARY_ID_RANGE.first,
            NotificationPolicy.LIVE_UPDATE_ID_RANGE.first,
            NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 1,
            NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 2,
            NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 3,
            NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 4,
            NotificationPolicy.ACCOUNT_SUMMARY_ID_RANGE.first,
            NotificationPolicy.ACCOUNT_SUMMARY_ID_RANGE.last,
            NotificationPolicy.EMAIL_ID_RANGE.first,
            NotificationPolicy.EMAIL_ID_RANGE.first + 1,
            NotificationPolicy.EMAIL_ID_RANGE.first + 2,
            NotificationPolicy.EMAIL_ID_RANGE.last,
            NotificationPolicy.STREAM_DIGEST_ID_RANGE.first,
            NotificationPolicy.STREAM_DIGEST_ID_RANGE.last,
            NotificationPolicy.REMINDER_ID_RANGE.first,
            NotificationPolicy.REMINDER_ID_RANGE.last,
        )

        val seen = mutableSetOf<Int>()
        for (notificationId in sampleIds) {
            for (slot in 0..7) {
                val requestCode = NotificationPolicy.pendingIntentRequestCode(notificationId, slot)
                assertTrue(
                    "Request code $requestCode must be positive for id=$notificationId slot=$slot",
                    requestCode > 0,
                )
                assertTrue(
                    "Duplicate request code $requestCode for id=$notificationId slot=$slot",
                    seen.add(requestCode),
                )
            }
        }
    }

    @Test
    fun isMailNotificationGroupMatchesOnlyMailGroups() {
        assertTrue(NotificationPolicy.isMailNotificationGroup(NotificationHelper.GROUP_NEW_MAIL))
        assertTrue(NotificationPolicy.isMailNotificationGroup("puremail_acc_acc1"))
        assertFalse(NotificationPolicy.isMailNotificationGroup(null))
        assertFalse(NotificationPolicy.isMailNotificationGroup(""))
        assertFalse(NotificationPolicy.isMailNotificationGroup("other_group"))
    }

    @Test
    fun streamKeyAndActiveBurstMatchingRespectsAccountMailboxAndPrimaryBypass() {
        val email = EmailSummary(
            id = "e1",
            accountId = "acc-1",
            threadId = "t1",
            subject = "[ci] Build #101 failed",
            receivedAt = 1_700_000_000_000.0,
            listId = "ci.example.org",
            streamKey = "list:ci.example.org",
        )
        val updateMsg = NewMessage(
            mailboxId = "1",
            email = email,
            category = Category.UPDATES,
        )
        val primaryMsg = updateMsg.copy(category = Category.PRIMARY)
        val burst = BurstStreamSummary(
            accountId = "acc-1",
            mailboxId = "1",
            streamKey = "list:ci.example.org",
            listId = "ci.example.org",
            threadIds = listOf("t1", "t2", "t3"),
            threadCount = 3,
            messageCount = 3,
        )

        assertEquals("list:ci.example.org", NotificationPolicy.streamKeyFor(updateMsg))
        assertEquals("ci.example.org", NotificationPolicy.listIdFor(updateMsg))
        assertEquals(burst, NotificationPolicy.matchingActiveBurst(updateMsg, listOf(burst)))
        assertNull(NotificationPolicy.matchingActiveBurst(primaryMsg, listOf(burst)))
        assertNull(
            NotificationPolicy.matchingActiveBurst(
                updateMsg,
                listOf(burst.copy(accountId = "acc-2")),
            ),
        )
    }
}
