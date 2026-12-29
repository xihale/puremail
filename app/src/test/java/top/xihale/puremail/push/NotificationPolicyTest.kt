package top.xihale.puremail.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.BypassSignals
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.SendingSignals
import top.xihale.puremail.core.StreamNotificationState
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.core.StreamRuleIndex
import top.xihale.puremail.core.StreamScopeKind
import top.xihale.puremail.data.UserSettings
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.TimeZone

class NotificationPolicyTest {
    private fun sampleSettings(
        quietHoursEnabled: Boolean = false,
        digestEnabled: Boolean = false,
    ): UserSettings =
        UserSettings(
            notificationsEnabled = true,
            notificationCategories = Category.entries.toSet(),
            notificationQuietHoursEnabled = quietHoursEnabled,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
            notificationBurstWindowMinutes = 15,
            notificationDigestEnabled = digestEnabled,
            notificationDigestHour = 8,
            notificationDigestMinute = 0,
            liveUpdatesEnabled = true,
        )

    private fun sampleMessage(
        id: String = "email-1",
        accountId: String = "acc-1",
        fromEmail: String = "updates@example.org",
        subject: String = "Build status #101",
        preview: String = "Pipeline completed successfully",
        category: Category = Category.UPDATES,
        signals: SendingSignals = SendingSignals(automated = true),
        listId: String? = null,
        streamKey: String? = null,
        isFlagged: Boolean = false,
        isAnswered: Boolean = false,
        isMuted: Boolean = false,
        bypassSignals: BypassSignals = BypassSignals(),
    ): NewMessage {
        val resolvedStreamKey =
            streamKey ?: listId
                ?.trim()
                ?.substringAfter('<', listId.trim())
                ?.substringBefore('>')
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "list:$it" }
                ?: "sender:${fromEmail.trim().lowercase()}"
        return NewMessage(
            mailboxId = "mb-inbox",
            category = category,
            email =
                EmailSummary(
                    id = id,
                    threadId = "th-$id",
                    accountId = accountId,
                    from = listOf(Address(name = "Automated Sender", email = fromEmail)),
                    to = emptyList(),
                    cc = emptyList(),
                    replyTo = emptyList(),
                    subject = subject,
                    preview = preview,
                    receivedAt = 1_700_000_000.0,
                    category = category,
                    isFlagged = isFlagged,
                    isAnswered = isAnswered,
                    listId = listId,
                    streamKey = resolvedStreamKey,
                    bypassSignals = bypassSignals,
                ),
            signals = signals,
            listId = listId,
            streamKey = resolvedStreamKey,
            bypassSignals = bypassSignals,
            isMuted = isMuted,
        )
    }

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
        val disabled =
            UserSettings(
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
        val base =
            UserSettings(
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
        val base =
            UserSettings(
                notificationsEnabled = true,
                silencedAccountIds = setOf("acc-muted"),
                notificationCategories = setOf(Category.PRIMARY),
            )
        val signals =
            listOf(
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
        val bands =
            listOf(
                "system_service" to NotificationPolicy.SYSTEM_SERVICE_ID_RANGE,
                "live_update" to NotificationPolicy.LIVE_UPDATE_ID_RANGE,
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

        val adversarialInputs =
            minValueHashInputs +
                listOf(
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
    fun burstCoalescing_sevenAutomatedArrivalsEmitOneAudibleAndSixSilentUpdates() {
        val settings = sampleSettings()
        val baseTimeMs = 1_700_000_000_000L
        var state: StreamNotificationState? = null
        var firstSummaryId = -1

        for (index in 1..7) {
            val nowMs = baseTimeMs + (index - 1) * 120_000L // 2 minutes apart (within 15 min window)
            val msg =
                sampleMessage(
                    id = "email-$index",
                    subject = "Automated status #$index",
                    listId = "Project Updates <updates.example.org>",
                )
            val decision =
                NotificationPolicy.decideNotification(
                    message = msg,
                    settings = settings,
                    streamState = state,
                    nowMs = nowMs,
                    currentHour = 14,
                )
            assertTrue("Expected CoalesceSummary for arrival $index", decision is NotificationDecision.CoalesceSummary)
            val coalesce = decision as NotificationDecision.CoalesceSummary
            assertEquals("list:updates.example.org", coalesce.streamKey)
            assertEquals(index, coalesce.burstCount)
            assertEquals(baseTimeMs, coalesce.windowStartedAtMs)

            if (index == 1) {
                assertTrue(coalesce.isInitialAlert)
                assertFalse(coalesce.silent)
                firstSummaryId = coalesce.summaryNotificationId
            } else {
                assertFalse(coalesce.isInitialAlert)
                assertTrue(coalesce.silent)
                assertEquals(firstSummaryId, coalesce.summaryNotificationId)
            }

            state =
                StreamNotificationState(
                    accountId = msg.email.accountId,
                    streamKey = coalesce.streamKey,
                    burstCount = coalesce.burstCount,
                    windowStartedAt = coalesce.windowStartedAtMs,
                    lastAlertedAt = if (coalesce.isInitialAlert) nowMs else (state?.lastAlertedAt ?: nowMs),
                    summaryNotificationId = coalesce.summaryNotificationId,
                )
        }
    }

    @Test
    fun pendingIntentRequestCodesAreUniqueAndPositiveForAdjacentIdsAndAllSlots() {
        val sampleIds =
            listOf(
                NotificationPolicy.SYSTEM_SERVICE_ID_RANGE.first,
                NotificationPolicy.SYSTEM_SERVICE_ID_RANGE.first + 1,
                NotificationPolicy.LIVE_UPDATE_ID_RANGE.first,
                NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 1,
                NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 2,
                NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 3,
                NotificationPolicy.LIVE_UPDATE_ID_RANGE.first + 4,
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
    fun actionSlotDeleteIsDistinctFromAllOtherNamedSlots() {
        val namedSlots =
            listOf(
                NotificationPolicy.ACTION_SLOT_OPEN,
                NotificationPolicy.ACTION_SLOT_MARK_READ,
                NotificationPolicy.ACTION_SLOT_ARCHIVE,
                NotificationPolicy.ACTION_SLOT_INLINE_REPLY,
                NotificationPolicy.ACTION_SLOT_COPY_CODE,
                NotificationPolicy.ACTION_SLOT_STREAM_TO_DIGEST,
                NotificationPolicy.ACTION_SLOT_STREAM_TO_SILENT,
                NotificationPolicy.ACTION_SLOT_DELETE,
            )
        assertEquals(8, namedSlots.toSet().size)
        assertEquals(7, NotificationPolicy.ACTION_SLOT_DELETE)

        val notificationId = NotificationPolicy.notificationIdForEmail("email-delete-slot")
        val codes = namedSlots.map { NotificationPolicy.pendingIntentRequestCode(notificationId, it) }
        assertEquals(namedSlots.size, codes.toSet().size)
        assertNotEquals(
            NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_ARCHIVE),
            NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_DELETE),
        )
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
    fun burstCoalescing_resetsAfterCooldownExpires() {
        val settings = sampleSettings()
        val startMs = 1_700_000_000_000L
        val msg = sampleMessage(listId = "<ci.example.org>")
        val first =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                nowMs = startMs,
                currentHour = 10,
            ) as NotificationDecision.CoalesceSummary

        val state =
            StreamNotificationState(
                accountId = msg.email.accountId,
                streamKey = first.streamKey,
                burstCount = 5,
                windowStartedAt = startMs,
                lastAlertedAt = startMs,
                summaryNotificationId = first.summaryNotificationId,
            )

        val afterCooldownMs = startMs + 15 * 60_000L + 1L
        val next =
            NotificationPolicy.decideNotification(
                message = msg.copy(email = msg.email.copy(id = "email-after")),
                settings = settings,
                streamState = state,
                nowMs = afterCooldownMs,
                currentHour = 10,
            ) as NotificationDecision.CoalesceSummary

        assertEquals(1, next.burstCount)
        assertTrue(next.isInitialAlert)
        assertFalse(next.silent)
        assertEquals(afterCooldownMs, next.windowStartedAtMs)
        assertEquals(first.summaryNotificationId, next.summaryNotificationId)
    }

    @Test
    fun urgentEscapeHatches_bypassBurstCoalescingAndDigestMode() {
        val settings = sampleSettings(digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val digestState =
            StreamNotificationState(
                accountId = "acc-1",
                streamKey = "list:alerts.example.org",
                burstCount = 3,
                windowStartedAt = nowMs - 60_000L,
                lastAlertedAt = nowMs - 60_000L,
                summaryNotificationId = 90_123,
            )
        val digestRules =
            listOf(
                StreamRule(
                    id = "rule-digest-alerts",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "list:alerts.example.org",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    updatedAt = nowMs.toDouble(),
                ),
            )

        // 1. OTP on API 36 -> PromotedLiveUpdate, on API 35 -> ImmediateAlert
        val otpMsg =
            sampleMessage(
                subject = "Your verification code",
                preview = "Your verification code is 482910. Valid for 10 minutes.",
                listId = "<alerts.example.org>",
            )
        val otpApi36 =
            NotificationPolicy.decideNotification(
                message = otpMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
                sdkInt = 36,
            )
        assertTrue(otpApi36 is NotificationDecision.PromotedLiveUpdate)
        assertEquals(LiveUpdateKind.OTP, (otpApi36 as NotificationDecision.PromotedLiveUpdate).kind)

        val otpApi35 =
            NotificationPolicy.decideNotification(
                message = otpMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
                sdkInt = 35,
            )
        assertTrue(otpApi35 is NotificationDecision.ImmediateAlert)
        assertEquals(UrgentReason.LIVE_UPDATE_OTP, (otpApi35 as NotificationDecision.ImmediateAlert).urgentReason)

        // 2. Pickup code -> PromotedLiveUpdate on API 36
        val pickupMsg =
            sampleMessage(
                subject = "Package arrived",
                preview = "您的快递已到达驿站，取件码：12-3-4567，请及时领取。",
                listId = "<alerts.example.org>",
            )
        val pickupDecision =
            NotificationPolicy.decideNotification(
                message = pickupMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
                sdkInt = 36,
            )
        assertTrue(pickupDecision is NotificationDecision.PromotedLiveUpdate)
        assertEquals(LiveUpdateKind.PICKUP, (pickupDecision as NotificationDecision.PromotedLiveUpdate).kind)

        // 3. Human PRIMARY without automated signals bypasses BURST_COALESCED -> ImmediateAlert
        val humanMsg =
            sampleMessage(
                fromEmail = "colleague@example.org",
                subject = "Lunch tomorrow?",
                preview = "Are you free at noon?",
                category = Category.PRIMARY,
                signals = SendingSignals(),
                listId = null,
            )
        val humanBurstDecision =
            NotificationPolicy.decideNotification(
                message = humanMsg,
                settings = settings,
                streamState = digestState,
                streamRules =
                    listOf(
                        StreamRule(
                            id = "rule-human-burst",
                            accountId = "acc-1",
                            scopeKind = StreamScopeKind.STREAM,
                            scopeValue = "sender:friend@example.org",
                            deliveryMode = DeliveryMode.BURST_COALESCED,
                            updatedAt = 0.0,
                        ),
                    ),
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(humanBurstDecision is NotificationDecision.ImmediateAlert)
        assertEquals(UrgentReason.HUMAN_PRIMARY, (humanBurstDecision as NotificationDecision.ImmediateAlert).urgentReason)

        // 4. Security alert -> ImmediateAlert
        val securityMsg =
            sampleMessage(
                subject = "Security alert: New sign-in detected",
                preview = "A new device signed into your account.",
                listId = "<alerts.example.org>",
            )
        val securityDecision =
            NotificationPolicy.decideNotification(
                message = securityMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(securityDecision is NotificationDecision.ImmediateAlert)
        assertEquals(UrgentReason.SECURITY_ALERT, (securityDecision as NotificationDecision.ImmediateAlert).urgentReason)

        // 5. Calendar invite -> ImmediateAlert
        val calendarMsg =
            sampleMessage(
                subject = "Invitation: Architecture Review @ Thu 2pm",
                preview = "You have been invited to the following event.",
                listId = "<alerts.example.org>",
            )
        val calendarDecision =
            NotificationPolicy.decideNotification(
                message = calendarMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(calendarDecision is NotificationDecision.ImmediateAlert)
        assertEquals(UrgentReason.CALENDAR_INVITE, (calendarDecision as NotificationDecision.ImmediateAlert).urgentReason)

        // 6. Starred / replied thread -> ImmediateAlert
        val starredMsg =
            sampleMessage(
                subject = "Automated status #99",
                preview = "All checks green",
                listId = "<alerts.example.org>",
                isFlagged = true,
            )
        val starredDecision =
            NotificationPolicy.decideNotification(
                message = starredMsg,
                settings = settings,
                streamState = digestState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(starredDecision is NotificationDecision.ImmediateAlert)
        assertEquals(UrgentReason.STARRED_OR_REPLIED, (starredDecision as NotificationDecision.ImmediateAlert).urgentReason)
    }

    @Test
    fun quietHours_forcesSilentOnInitialBurstAndUrgentEscapeHatches() {
        val settings = sampleSettings(quietHoursEnabled = true)
        val nowMs = 1_700_000_000_000L

        val burst =
            NotificationPolicy.decideNotification(
                message = sampleMessage(listId = "<ci.example.org>"),
                settings = settings,
                streamState = null,
                nowMs = nowMs,
                currentHour = 23,
            ) as NotificationDecision.CoalesceSummary
        assertTrue(burst.isInitialAlert)
        assertTrue(burst.silent)

        val human =
            NotificationPolicy.decideNotification(
                message =
                    sampleMessage(
                        category = Category.PRIMARY,
                        signals = SendingSignals(),
                        subject = "Quick question",
                        preview = "Can you check this?",
                    ),
                settings = settings,
                streamState = null,
                nowMs = nowMs,
                currentHour = 23,
            ) as NotificationDecision.ImmediateAlert
        assertTrue(human.silent)
    }

    @Test
    fun perStreamDeliveryModeOverrides_instantDigestAndSilent() {
        val settings = sampleSettings(digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val msg = sampleMessage(listId = "<digest.example.org>")

        fun rulesWith(mode: DeliveryMode) =
            listOf(
                StreamRule(
                    id = "rule-${mode.name}",
                    accountId = msg.email.accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "list:digest.example.org",
                    deliveryMode = mode,
                    updatedAt = nowMs.toDouble(),
                ),
            )

        val instant =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = rulesWith(DeliveryMode.INSTANT),
                nowMs = nowMs,
                currentHour = 12,
            )
        assertTrue(instant is NotificationDecision.ImmediateAlert)

        val digest =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = rulesWith(DeliveryMode.SCHEDULED_DIGEST),
                nowMs = nowMs,
                currentHour = 12,
                timeZone = TimeZone.getTimeZone("UTC"),
            )
        assertTrue(digest is NotificationDecision.EnqueueDigest)
        assertTrue((digest as NotificationDecision.EnqueueDigest).scheduledForMs > nowMs)

        val silent =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = rulesWith(DeliveryMode.SILENT_IN_INBOX),
                nowMs = nowMs,
                currentHour = 12,
            )
        assertTrue(silent is NotificationDecision.SuppressSilent)
        assertEquals("stream_silent", (silent as NotificationDecision.SuppressSilent).reason)
    }

    @Test
    fun decideNotification_enforcesStreamRuleScopePrecedenceAndAccountSpecificity() {
        val settings = sampleSettings(digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val msg =
            sampleMessage(
                accountId = "acc-1",
                fromEmail = "alerts@ci.example.com",
                category = Category.UPDATES,
                streamKey = "sender:alerts@ci.example.com",
            )

        val categoryRule = StreamRule("r-cat", null, StreamScopeKind.CATEGORY, "updates", DeliveryMode.SILENT_IN_INBOX, 1.0)
        val domainRule = StreamRule("r-dom", null, StreamScopeKind.DOMAIN, "ci.example.com", DeliveryMode.SCHEDULED_DIGEST, 2.0)
        val senderGlobal = StreamRule("r-snd-g", null, StreamScopeKind.SENDER, "alerts@ci.example.com", DeliveryMode.INSTANT, 3.0)
        val senderAccount =
            StreamRule("r-snd-a", "acc-1", StreamScopeKind.SENDER, "alerts@ci.example.com", DeliveryMode.SILENT_IN_INBOX, 4.0)
        val streamRule = StreamRule("r-str", "acc-1", StreamScopeKind.STREAM, "sender:alerts@ci.example.com", DeliveryMode.INSTANT, 5.0)
        val otherAccountRule =
            StreamRule("r-other", "acc-2", StreamScopeKind.STREAM, "sender:alerts@ci.example.com", DeliveryMode.SILENT_IN_INBOX, 6.0)

        // Category alone -> SuppressSilent
        assertTrue(
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(categoryRule, otherAccountRule),
                nowMs = nowMs,
                currentHour = 12,
            ) is NotificationDecision.SuppressSilent,
        )
        // Domain beats category -> EnqueueDigest
        assertTrue(
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(categoryRule, domainRule),
                nowMs = nowMs,
                currentHour = 12,
                timeZone = TimeZone.getTimeZone("UTC"),
            ) is NotificationDecision.EnqueueDigest,
        )
        // Global sender beats domain -> ImmediateAlert
        assertTrue(
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(categoryRule, domainRule, senderGlobal),
                nowMs = nowMs,
                currentHour = 12,
            ) is NotificationDecision.ImmediateAlert,
        )
        // Account-specific sender beats global sender -> SuppressSilent
        assertTrue(
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(categoryRule, domainRule, senderGlobal, senderAccount),
                nowMs = nowMs,
                currentHour = 12,
            ) is NotificationDecision.SuppressSilent,
        )
        // Stream beats sender, domain, and category -> ImmediateAlert
        assertTrue(
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(categoryRule, domainRule, senderGlobal, senderAccount, streamRule, otherAccountRule),
                nowMs = nowMs,
                currentHour = 12,
            ) is NotificationDecision.ImmediateAlert,
        )
    }

    @Test
    fun crossAccountIsolation_notificationIdsDifferPerAccount() {
        val key = "list:updates.example.org"
        val id1 = NotificationPolicy.streamSummaryNotificationId("acc-1", key)
        val id2 = NotificationPolicy.streamSummaryNotificationId("acc-2", key)
        assertNotEquals(id1, id2)
        assertTrue(id1 >= 90_000)
        assertTrue(id2 >= 90_000)

        val digest1 = NotificationPolicy.digestNotificationId("acc-1")
        val digest2 = NotificationPolicy.digestNotificationId("acc-2")
        assertNotEquals(digest1, digest2)
        assertTrue(digest1 >= 110_000)
        assertTrue(digest2 >= 110_000)
    }

    @Test
    fun canonicalStreamKey_usesRustDerivedKeyFromMessageOrEmail() {
        val listMsg =
            sampleMessage(
                fromEmail = "bot-123456@mail.example.org",
                subject = "Different subject #999",
                listId = "Engineering Updates <eng-updates.example.org>",
                streamKey = "list:eng-updates.example.org",
            )
        assertEquals("list:eng-updates.example.org", NotificationPolicy.canonicalStreamKey(listMsg))
        assertEquals("list:eng-updates.example.org", NotificationPolicy.canonicalStreamKey(listMsg.email))

        val fallbackToEmailKey = listMsg.copy(streamKey = null)
        assertEquals("list:eng-updates.example.org", NotificationPolicy.canonicalStreamKey(fallbackToEmailKey))

        val missingKey = fallbackToEmailKey.copy(email = fallbackToEmailKey.email.copy(streamKey = null))
        assertNull(NotificationPolicy.canonicalStreamKey(missingKey))
    }

    @Test
    fun nextDigestTriggerMillis_schedulesTodayOrRollsToTomorrow() {
        val utc = TimeZone.getTimeZone("UTC")
        val settings =
            sampleSettings(digestEnabled = true).copy(
                notificationDigestHour = 8,
                notificationDigestMinute = 30,
            )

        val morningBefore =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 7, 15, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val triggerBefore = NotificationPolicy.nextDigestTriggerMillis(settings, morningBefore.timeInMillis, utc)
        val calBefore = Calendar.getInstance(utc).apply { timeInMillis = triggerBefore }
        assertEquals(10, calBefore.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, calBefore.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, calBefore.get(Calendar.MINUTE))

        val morningAfter =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 8, 30, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val triggerAfter = NotificationPolicy.nextDigestTriggerMillis(settings, morningAfter.timeInMillis, utc)
        val calAfter = Calendar.getInstance(utc).apply { timeInMillis = triggerAfter }
        assertEquals(11, calAfter.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, calAfter.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, calAfter.get(Calendar.MINUTE))
    }

    @Test
    fun nextDigestTriggerMillis_handlesMonthAndDstRollover() {
        val settings =
            sampleSettings(digestEnabled = true).copy(
                notificationDigestHour = 8,
                notificationDigestMinute = 30,
            )

        // Month rollover in UTC: Jan 31 09:00 -> Feb 1 08:30
        val utc = TimeZone.getTimeZone("UTC")
        val utcZone = ZoneId.of("UTC")
        val jan31Ms = ZonedDateTime.of(2026, 1, 31, 9, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val feb1Trigger =
            Instant
                .ofEpochMilli(NotificationPolicy.nextDigestTriggerMillis(settings, jan31Ms, utc))
                .atZone(utcZone)
        assertEquals(2026, feb1Trigger.year)
        assertEquals(2, feb1Trigger.monthValue)
        assertEquals(1, feb1Trigger.dayOfMonth)
        assertEquals(8, feb1Trigger.hour)
        assertEquals(30, feb1Trigger.minute)
        assertEquals(0, feb1Trigger.second)

        // DST spring-forward in America/New_York: 2026-03-07 09:00 EST -> 2026-03-08 08:30 EDT (22.5h later)
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val nyZone = ZoneId.of("America/New_York")
        val beforeSpringDst = ZonedDateTime.of(2026, 3, 7, 9, 0, 0, 0, nyZone)
        val springTriggerMs =
            NotificationPolicy.nextDigestTriggerMillis(
                settings = settings,
                nowMs = beforeSpringDst.toInstant().toEpochMilli(),
                timeZone = nyTz,
            )
        val springTrigger = Instant.ofEpochMilli(springTriggerMs).atZone(nyZone)
        assertEquals(2026, springTrigger.year)
        assertEquals(3, springTrigger.monthValue)
        assertEquals(8, springTrigger.dayOfMonth)
        assertEquals(8, springTrigger.hour)
        assertEquals(30, springTrigger.minute)
        assertEquals(
            beforeSpringDst.toInstant().toEpochMilli() + (22 * 60 + 30) * 60_000L,
            springTriggerMs,
        )

        // DST fall-back in America/New_York: 2026-10-31 09:00 EDT -> 2026-11-01 08:30 EST (24.5h later)
        val beforeFallDst = ZonedDateTime.of(2026, 10, 31, 9, 0, 0, 0, nyZone)
        val fallTriggerMs =
            NotificationPolicy.nextDigestTriggerMillis(
                settings = settings,
                nowMs = beforeFallDst.toInstant().toEpochMilli(),
                timeZone = nyTz,
            )
        val fallTrigger = Instant.ofEpochMilli(fallTriggerMs).atZone(nyZone)
        assertEquals(2026, fallTrigger.year)
        assertEquals(11, fallTrigger.monthValue)
        assertEquals(1, fallTrigger.dayOfMonth)
        assertEquals(8, fallTrigger.hour)
        assertEquals(30, fallTrigger.minute)
        assertEquals(
            beforeFallDst.toInstant().toEpochMilli() + (24 * 60 + 30) * 60_000L,
            fallTriggerMs,
        )
    }

    @Test
    fun nextDigestTriggerMillis_shiftsQuietHoursDeferralsToQuietHoursEnd() {
        val utc = TimeZone.getTimeZone("UTC")

        // 1. Overnight quiet hours (22:00..07:00), digest at 23:30 (before midnight) -> next day 07:00
        val overnightPreMidnight =
            sampleSettings(quietHoursEnabled = true, digestEnabled = true).copy(
                quietHoursStartHour = 22,
                quietHoursEndHour = 7,
                notificationDigestHour = 23,
                notificationDigestMinute = 30,
            )
        val afternoon =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 14, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calOvernightPre =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(overnightPreMidnight, afternoon.timeInMillis, utc)
            }
        assertEquals(11, calOvernightPre.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, calOvernightPre.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calOvernightPre.get(Calendar.MINUTE))

        // Called right at 23:30 during quiet hours -> still wakes at next day 07:00 (not 24h later)
        val atDigestInQuiet =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 23, 30, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calDeferredPre =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(overnightPreMidnight, atDigestInQuiet.timeInMillis, utc)
            }
        assertEquals(11, calDeferredPre.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, calDeferredPre.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calDeferredPre.get(Calendar.MINUTE))

        // Called after midnight (02:00 on May 11) -> yesterday's 23:30 digest shifted to May 11 07:00
        val afterMidnight =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 11, 2, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calAfterMidnight =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(overnightPreMidnight, afterMidnight.timeInMillis, utc)
            }
        assertEquals(11, calAfterMidnight.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, calAfterMidnight.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calAfterMidnight.get(Calendar.MINUTE))

        // 2. Overnight quiet hours (22:00..07:00), digest at 02:30 (after midnight) -> same day 07:00
        val overnightPostMidnight =
            overnightPreMidnight.copy(
                notificationDigestHour = 2,
                notificationDigestMinute = 30,
            )
        val earlyMorning =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 1, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calOvernightPost =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(overnightPostMidnight, earlyMorning.timeInMillis, utc)
            }
        assertEquals(10, calOvernightPost.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, calOvernightPost.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calOvernightPost.get(Calendar.MINUTE))

        // 3. Daytime quiet hours (09:00..17:00), digest at 12:00 -> same day 17:00
        val daytimeQuiet =
            sampleSettings(quietHoursEnabled = true, digestEnabled = true).copy(
                quietHoursStartHour = 9,
                quietHoursEndHour = 17,
                notificationDigestHour = 12,
                notificationDigestMinute = 0,
            )
        val morning =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 8, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calDaytime =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(daytimeQuiet, morning.timeInMillis, utc)
            }
        assertEquals(10, calDaytime.get(Calendar.DAY_OF_MONTH))
        assertEquals(17, calDaytime.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calDaytime.get(Calendar.MINUTE))

        // 4. Equal quiet-hours bounds (22:00..22:00) -> disabled, digest time must not shift
        val equalBounds =
            sampleSettings(quietHoursEnabled = true, digestEnabled = true).copy(
                quietHoursStartHour = 22,
                quietHoursEndHour = 22,
                notificationDigestHour = 22,
                notificationDigestMinute = 30,
            )
        val calEqual =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.nextDigestTriggerMillis(equalBounds, afternoon.timeInMillis, utc)
            }
        assertEquals(10, calEqual.get(Calendar.DAY_OF_MONTH))
        assertEquals(22, calEqual.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, calEqual.get(Calendar.MINUTE))

        // 5. advancePastQuietHours directly advances a quiet-hours timestamp to endHour:00
        val quietTimestamp =
            Calendar.getInstance(utc).apply {
                set(2026, Calendar.MAY, 10, 23, 15, 0)
                set(Calendar.MILLISECOND, 0)
            }
        val calAdvanced =
            Calendar.getInstance(utc).apply {
                timeInMillis = NotificationPolicy.advancePastQuietHours(quietTimestamp.timeInMillis, overnightPreMidnight, utc)
            }
        assertEquals(11, calAdvanced.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, calAdvanced.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, calAdvanced.get(Calendar.MINUTE))
    }

    @Test
    fun decideNotification_whenDigestDisabledFallsBackToBurstForAutomatedAndInstantForHuman() {
        val disabledSettings = sampleSettings(digestEnabled = false)
        val nowMs = 1_700_000_000_000L

        val automatedMsg =
            sampleMessage(
                fromEmail = "ci@example.org",
                category = Category.UPDATES,
                signals = SendingSignals(automated = true),
                listId = "<ci.example.org>",
            )
        val automatedDigestRule =
            listOf(
                StreamRule(
                    id = "r-auto-digest",
                    accountId = automatedMsg.email.accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "list:ci.example.org",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    updatedAt = 1.0,
                ),
            )
        val automatedDecision =
            NotificationPolicy.decideNotification(
                message = automatedMsg,
                settings = disabledSettings,
                streamState = null,
                streamRules = automatedDigestRule,
                nowMs = nowMs,
                currentHour = 12,
            )
        assertTrue(
            "Expected CoalesceSummary for automated stream when digest is disabled, got $automatedDecision",
            automatedDecision is NotificationDecision.CoalesceSummary,
        )

        val humanMsg =
            sampleMessage(
                fromEmail = "alice@example.org",
                category = Category.PRIMARY,
                signals = SendingSignals(),
                listId = null,
            )
        val humanDigestRule =
            listOf(
                StreamRule(
                    id = "r-human-digest",
                    accountId = humanMsg.email.accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "sender:alice@example.org",
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    updatedAt = 1.0,
                ),
            )
        val humanDecision =
            NotificationPolicy.decideNotification(
                message = humanMsg,
                settings = disabledSettings,
                streamState = null,
                streamRules = humanDigestRule,
                nowMs = nowMs,
                currentHour = 12,
            )
        assertTrue(
            "Expected ImmediateAlert for human mail when digest is disabled, got $humanDecision",
            humanDecision is NotificationDecision.ImmediateAlert,
        )
        assertEquals(UrgentReason.HUMAN_PRIMARY, (humanDecision as NotificationDecision.ImmediateAlert).urgentReason)

        // SILENT_IN_INBOX remains suppressed even when global digest is disabled.
        val silentRule =
            listOf(
                StreamRule(
                    id = "r-silent",
                    accountId = automatedMsg.email.accountId,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "list:ci.example.org",
                    deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                    updatedAt = 1.0,
                ),
            )
        val silentDecision =
            NotificationPolicy.decideNotification(
                message = automatedMsg,
                settings = disabledSettings,
                streamState = null,
                streamRules = silentRule,
                nowMs = nowMs,
                currentHour = 12,
            )
        assertTrue(silentDecision is NotificationDecision.SuppressSilent)
    }

    @Test
    fun decideNotification_persistedBypassSignalsAlertInDefaultExcludedCategories() {
        // Default UserSettings only enables PRIMARY and TRANSACTIONS (UPDATES & PROMOTIONS disabled)
        val defaultSettings =
            UserSettings(
                notificationsEnabled = true,
                liveUpdatesEnabled = true,
            )
        val nowMs = 1_700_000_000_000L

        for (category in listOf(Category.UPDATES, Category.PROMOTIONS)) {
            // 1. OTP bypass without matching Kotlin regex -> ImmediateAlert(LIVE_UPDATE_OTP)
            val otpFallback =
                NotificationPolicy.decideNotification(
                    message =
                        sampleMessage(
                            subject = "Account message",
                            preview = "Sign-in step",
                            category = category,
                            bypassSignals = BypassSignals(otpCode = true),
                        ),
                    settings = defaultSettings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 14,
                    sdkInt = 36,
                )
            assertTrue("Expected ImmediateAlert for OTP in $category", otpFallback is NotificationDecision.ImmediateAlert)
            assertEquals(UrgentReason.LIVE_UPDATE_OTP, (otpFallback as NotificationDecision.ImmediateAlert).urgentReason)

            // 2. OTP bypass with extractable code on API 36 -> PromotedLiveUpdate(OTP)
            val otpPromoted =
                NotificationPolicy.decideNotification(
                    message =
                        sampleMessage(
                            subject = "One-time code",
                            preview = "Your verification code is 739104.",
                            category = category,
                            bypassSignals = BypassSignals(otpCode = true),
                        ),
                    settings = defaultSettings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 14,
                    sdkInt = 36,
                )
            assertTrue("Expected PromotedLiveUpdate for OTP in $category", otpPromoted is NotificationDecision.PromotedLiveUpdate)
            assertEquals(LiveUpdateKind.OTP, (otpPromoted as NotificationDecision.PromotedLiveUpdate).kind)

            // 3. Security alert bypass without keyword match -> ImmediateAlert(SECURITY_ALERT)
            val security =
                NotificationPolicy.decideNotification(
                    message =
                        sampleMessage(
                            subject = "Account notice",
                            preview = "Please review recent activity.",
                            category = category,
                            bypassSignals = BypassSignals(securityAlert = true),
                        ),
                    settings = defaultSettings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 14,
                )
            assertTrue("Expected ImmediateAlert for securityAlert in $category", security is NotificationDecision.ImmediateAlert)
            assertEquals(UrgentReason.SECURITY_ALERT, (security as NotificationDecision.ImmediateAlert).urgentReason)

            // 4. Calendar bypass (e.g. unopened BODYSTRUCTURE invite) without keyword match -> ImmediateAlert(CALENDAR_INVITE)
            val calendar =
                NotificationPolicy.decideNotification(
                    message =
                        sampleMessage(
                            subject = "Quarterly sync",
                            preview = "See attached details.",
                            category = category,
                            bypassSignals = BypassSignals(hasCalendar = true),
                        ),
                    settings = defaultSettings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 14,
                )
            assertTrue("Expected ImmediateAlert for hasCalendar in $category", calendar is NotificationDecision.ImmediateAlert)
            assertEquals(UrgentReason.CALENDAR_INVITE, (calendar as NotificationDecision.ImmediateAlert).urgentReason)
        }

        // Master toggle, silenced account, and quiet hours still apply to persisted bypass signals
        val urgentMsg =
            sampleMessage(
                subject = "Account notice",
                preview = "Review",
                category = Category.UPDATES,
                bypassSignals = BypassSignals(securityAlert = true),
            )
        val masterOff =
            NotificationPolicy.decideNotification(
                message = urgentMsg,
                settings = defaultSettings.copy(notificationsEnabled = false),
                streamState = null,
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(masterOff is NotificationDecision.SuppressSilent)

        val accountSilenced =
            NotificationPolicy.decideNotification(
                message = urgentMsg,
                settings = defaultSettings.copy(silencedAccountIds = setOf("acc-1")),
                streamState = null,
                nowMs = nowMs,
                currentHour = 14,
            )
        assertTrue(accountSilenced is NotificationDecision.SuppressSilent)

        val duringQuietHours =
            NotificationPolicy.decideNotification(
                message = urgentMsg,
                settings =
                    defaultSettings.copy(
                        notificationQuietHoursEnabled = true,
                        quietHoursStartHour = 22,
                        quietHoursEndHour = 7,
                    ),
                streamState = null,
                nowMs = nowMs,
                currentHour = 23,
            )
        assertTrue(duringQuietHours is NotificationDecision.ImmediateAlert)
        assertTrue((duringQuietHours as NotificationDecision.ImmediateAlert).silent)
    }

    @Test
    fun decideNotification_streamSilentAndDigestOverrideHumanPrimaryButNotUrgentSafetyBypasses() {
        val settings = sampleSettings(digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")

        val routineHumanPrimary =
            sampleMessage(
                fromEmail = "colleague@example.org",
                subject = "Lunch tomorrow?",
                preview = "Are you free at noon?",
                category = Category.PRIMARY,
                signals = SendingSignals(),
                listId = null,
                bypassSignals = BypassSignals(humanCorrespondent = true),
            )
        val streamKey = NotificationPolicy.canonicalStreamKey(routineHumanPrimary)!!
        val streamState =
            StreamNotificationState(
                accountId = "acc-1",
                streamKey = streamKey,
            )
        val silentRules =
            listOf(
                StreamRule(
                    id = "rule-silent",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamKey,
                    deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                    updatedAt = 0.0,
                ),
            )
        val digestRules =
            listOf(
                StreamRule(
                    id = "rule-digest",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamKey,
                    deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                    updatedAt = 0.0,
                ),
            )

        // Routine human PRIMARY message respects explicit SILENT_IN_INBOX and SCHEDULED_DIGEST overrides
        val silentDecision =
            NotificationPolicy.decideNotification(
                message = routineHumanPrimary,
                settings = settings,
                streamState = streamState,
                streamRules = silentRules,
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(silentDecision is NotificationDecision.SuppressSilent)
        assertEquals("stream_silent", (silentDecision as NotificationDecision.SuppressSilent).reason)

        val digestDecision =
            NotificationPolicy.decideNotification(
                message = routineHumanPrimary,
                settings = settings,
                streamState = streamState,
                streamRules = digestRules,
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(digestDecision is NotificationDecision.EnqueueDigest)

        // Urgent safety bypasses from the SAME muted/digest stream still alert immediately
        val urgentCases =
            listOf(
                BypassSignals(otpCode = true) to UrgentReason.LIVE_UPDATE_OTP,
                BypassSignals(securityAlert = true) to UrgentReason.SECURITY_ALERT,
                BypassSignals(hasCalendar = true) to UrgentReason.CALENDAR_INVITE,
            )
        for (overrideRules in listOf(silentRules, digestRules)) {
            for ((bypass, expectedReason) in urgentCases) {
                val urgentMsg =
                    routineHumanPrimary.copy(
                        bypassSignals = bypass,
                        email =
                            routineHumanPrimary.email.copy(
                                subject = "Routine subject",
                                preview = "Routine preview",
                                bypassSignals = bypass,
                            ),
                    )
                val decision =
                    NotificationPolicy.decideNotification(
                        message = urgentMsg,
                        settings = settings,
                        streamState = streamState,
                        streamRules = overrideRules,
                        nowMs = nowMs,
                        currentHour = 14,
                        timeZone = utc,
                    )
                assertTrue(
                    "Expected ImmediateAlert for $bypass under ${overrideRules.first().deliveryMode}, got $decision",
                    decision is NotificationDecision.ImmediateAlert,
                )
                assertEquals(expectedReason, (decision as NotificationDecision.ImmediateAlert).urgentReason)
            }
        }
    }

    @Test
    fun blockedSenderSuppressesNotificationsEvenWithUrgentSignals() {
        val settings = sampleSettings(quietHoursEnabled = false, digestEnabled = false)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")
        val blockedEmail = "spammer@evil.example"

        val msg =
            sampleMessage(
                id = "blocked-1",
                fromEmail = blockedEmail,
                subject = "Your verification code is 123456",
                preview = "Security alert: sign-in detected",
                category = Category.PRIMARY,
                signals = SendingSignals(automated = false),
                bypassSignals = BypassSignals(otpCode = true, securityAlert = true),
            )
        val blockRules =
            listOf(
                StreamRule(
                    id = "rule-block-1",
                    accountId = null,
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = blockedEmail,
                    deliveryMode = DeliveryMode.BLOCK,
                    updatedAt = (nowMs - 60_000L).toDouble() / 1000.0,
                ),
            )

        val decision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                streamRules = blockRules,
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )

        assertTrue("Expected SuppressSilent for blocked sender, got $decision", decision is NotificationDecision.SuppressSilent)
        assertEquals("sender_blocked", (decision as NotificationDecision.SuppressSilent).reason)
    }

    @Test
    fun blockedSenderOverridesStreamCadenceRulesAndUrgentSignals() {
        val settings = sampleSettings(quietHoursEnabled = false, digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")
        val blockedEmail = "spammer@lists.example"
        val streamKey = "list:promo.lists.example"

        val routineMsg =
            sampleMessage(
                id = "blocked-stream-routine",
                accountId = "acc-1",
                fromEmail = blockedEmail,
                subject = "Weekly promo",
                preview = "Check out our latest deals",
                category = Category.UPDATES,
                signals = SendingSignals(automated = true),
                listId = "<promo.lists.example>",
                streamKey = streamKey,
            )
        val urgentMsg =
            sampleMessage(
                id = "blocked-stream-urgent",
                accountId = "acc-1",
                fromEmail = blockedEmail,
                subject = "Your verification code is 654321",
                preview = "Security alert: sign-in detected",
                category = Category.PRIMARY,
                signals = SendingSignals(automated = false),
                listId = "<promo.lists.example>",
                streamKey = streamKey,
                bypassSignals = BypassSignals(otpCode = true, securityAlert = true, hasCalendar = true),
            )

        for (streamMode in listOf(
            DeliveryMode.INSTANT,
            DeliveryMode.BURST_COALESCED,
            DeliveryMode.SCHEDULED_DIGEST,
            DeliveryMode.SILENT_IN_INBOX,
        )) {
            val streamRule =
                StreamRule(
                    id = "rule-stream-${streamMode.name}",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = streamKey,
                    deliveryMode = streamMode,
                    updatedAt = 1.0,
                )
            val accountBlockRule =
                StreamRule(
                    id = "rule-block-acc1",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = blockedEmail,
                    deliveryMode = DeliveryMode.BLOCK,
                    updatedAt = 2.0,
                )

            val routineDecision =
                NotificationPolicy.decideNotification(
                    message = routineMsg,
                    settings = settings,
                    streamState = null,
                    streamRules = listOf(streamRule, accountBlockRule),
                    nowMs = nowMs,
                    currentHour = 14,
                    timeZone = utc,
                )
            assertTrue(
                "Expected SuppressSilent for $streamMode + SENDER BLOCK, got $routineDecision",
                routineDecision is NotificationDecision.SuppressSilent,
            )
            assertEquals("sender_blocked", (routineDecision as NotificationDecision.SuppressSilent).reason)

            val urgentDecision =
                NotificationPolicy.decideNotification(
                    message = urgentMsg,
                    settings = settings,
                    streamState = null,
                    streamRules = listOf(streamRule, accountBlockRule),
                    nowMs = nowMs,
                    currentHour = 14,
                    timeZone = utc,
                )
            assertTrue(
                "Expected SuppressSilent for urgent message with $streamMode + SENDER BLOCK, got $urgentDecision",
                urgentDecision is NotificationDecision.SuppressSilent,
            )
            assertEquals("sender_blocked", (urgentDecision as NotificationDecision.SuppressSilent).reason)
        }

        // Removing the SENDER block rule automatically resumes the preserved STREAM cadence rule.
        val preservedInstantStreamRule =
            StreamRule(
                id = "rule-stream-instant",
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = streamKey,
                deliveryMode = DeliveryMode.INSTANT,
                updatedAt = 1.0,
            )
        val afterUnblockDecision =
            NotificationPolicy.decideNotification(
                message = routineMsg,
                settings = settings,
                streamState = null,
                streamRules = listOf(preservedInstantStreamRule),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(
            "Expected preserved STREAM INSTANT rule to resume after unblock, got $afterUnblockDecision",
            afterUnblockDecision is NotificationDecision.ImmediateAlert,
        )
    }

    @Test
    fun blockedSenderAccountScoping_globalBlocksAllAccountsAndAccountScopedBlocksOnlyTarget() {
        val settings = sampleSettings(quietHoursEnabled = false, digestEnabled = false)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")
        val sender = "alerts@vendor.example"
        val streamKey = "sender:$sender"

        val acc1Msg = sampleMessage(id = "m-acc1", accountId = "acc-1", fromEmail = sender, streamKey = streamKey)
        val acc2Msg = sampleMessage(id = "m-acc2", accountId = "acc-2", fromEmail = sender, streamKey = streamKey)

        val globalStreamInstant =
            StreamRule("r-str-g", null, StreamScopeKind.STREAM, streamKey, DeliveryMode.INSTANT, 1.0)
        val acc1SenderInstant =
            StreamRule("r-snd-a1", "acc-1", StreamScopeKind.SENDER, sender, DeliveryMode.INSTANT, 2.0)
        val acc1SenderBlock =
            StreamRule("r-blk-a1", "acc-1", StreamScopeKind.SENDER, sender, DeliveryMode.BLOCK, 3.0)
        val globalSenderBlock =
            StreamRule("r-blk-g", null, StreamScopeKind.SENDER, sender, DeliveryMode.BLOCK, 4.0)

        // Account-scoped block silences acc-1 even with global STREAM INSTANT, but does not block acc-2.
        val acc1ScopedDecision =
            NotificationPolicy.decideNotification(
                message = acc1Msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(globalStreamInstant, acc1SenderBlock),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(acc1ScopedDecision is NotificationDecision.SuppressSilent)
        assertEquals("sender_blocked", (acc1ScopedDecision as NotificationDecision.SuppressSilent).reason)

        val acc2WithAcc1Block =
            NotificationPolicy.decideNotification(
                message = acc2Msg,
                settings = settings,
                streamState = null,
                streamRules = listOf(globalStreamInstant, acc1SenderBlock),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(acc2WithAcc1Block is NotificationDecision.ImmediateAlert)

        // Global block silences both acc-1 (even with account-scoped SENDER INSTANT) and acc-2.
        for (msg in listOf(acc1Msg, acc2Msg)) {
            val globalBlockDecision =
                NotificationPolicy.decideNotification(
                    message = msg,
                    settings = settings,
                    streamState = null,
                    streamRules = listOf(globalStreamInstant, acc1SenderInstant, globalSenderBlock),
                    nowMs = nowMs,
                    currentHour = 14,
                    timeZone = utc,
                )
            assertTrue(
                "Expected global SENDER BLOCK to silence ${msg.email.accountId}, got $globalBlockDecision",
                globalBlockDecision is NotificationDecision.SuppressSilent,
            )
            assertEquals("sender_blocked", (globalBlockDecision as NotificationDecision.SuppressSilent).reason)
        }
    }

    @Test
    fun scheduledDigestEnqueuesAfterAutoEnableAndFallsBackWhenManuallyDisabled() {
        val utc = TimeZone.getTimeZone("UTC")
        val nowMs = Instant.parse("2026-04-01T14:00:00Z").toEpochMilli()
        val msg = sampleMessage(id = "m-digest", fromEmail = "ci@example.org", listId = "<ci.example.org>")
        val digestRule =
            StreamRule(
                id = "r-digest",
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "list:ci.example.org",
                deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                updatedAt = 1.0,
            )

        // Default UserSettings has notificationDigestEnabled = false -> downgrades automated stream to burst
        val defaultSettings =
            UserSettings(
                notificationsEnabled = true,
                notificationCategories = Category.entries.toSet(),
            )
        assertFalse(defaultSettings.notificationDigestEnabled)
        val downgradedDecision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = defaultSettings,
                streamState = null,
                streamRules = listOf(digestRule),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(
            "Expected burst fallback when digest is off, got $downgradedDecision",
            downgradedDecision is NotificationDecision.CoalesceSummary,
        )

        // Once auto-enabled, the same rule routes subsequent messages into EnqueueDigest
        val enabledSettings = defaultSettings.copy(notificationDigestEnabled = true)
        val digestDecision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = enabledSettings,
                streamState = null,
                streamRules = listOf(digestRule),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue("Expected EnqueueDigest when digest is enabled, got $digestDecision", digestDecision is NotificationDecision.EnqueueDigest)

        // Turning off digest in Settings later falls back while keeping the saved StreamRule intact
        val pausedSettings = enabledSettings.copy(notificationDigestEnabled = false)
        val pausedDecision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = pausedSettings,
                streamState = null,
                streamRules = listOf(digestRule),
                nowMs = nowMs,
                currentHour = 14,
                timeZone = utc,
            )
        assertTrue(
            "Expected fallback after pausing digest, got $pausedDecision",
            pausedDecision is NotificationDecision.CoalesceSummary,
        )
    }

    @Test
    fun decideNotification_disablesLiveUpdatePromotionWhenAppLockIsEnabled() {
        val otpMsg =
            NewMessage(
                mailboxId = "mb-1",
                category = Category.PRIMARY,
                email =
                    EmailSummary(
                        id = "email-otp-lock",
                        threadId = "th-otp-lock",
                        accountId = "acc-1",
                        from = listOf(Address(name = "GitHub", email = "noreply@github.com")),
                        to = emptyList(),
                        cc = emptyList(),
                        replyTo = emptyList(),
                        subject = "Your verification code is 482910",
                        preview = "Use code 482910 within 5 minutes.",
                        receivedAt = 1_700_000_000_000.0,
                    ),
                signals = SendingSignals(automated = true),
            )
        val unlockedSettings =
            UserSettings(
                notificationsEnabled = true,
                liveUpdatesEnabled = true,
                notificationPrivacyHideContent = false,
                appLockEnabled = false,
            )
        val lockedSettings = unlockedSettings.copy(appLockEnabled = true)

        val unlockedDecision =
            NotificationPolicy.decideNotification(
                message = otpMsg,
                settings = unlockedSettings,
                streamState = null,
                nowMs = 1_700_000_000_000L,
                currentHour = 12,
                sdkInt = 36,
            )
        assertTrue(
            "Expected PromotedLiveUpdate when App Lock is off, got $unlockedDecision",
            unlockedDecision is NotificationDecision.PromotedLiveUpdate,
        )

        val lockedDecision =
            NotificationPolicy.decideNotification(
                message = otpMsg,
                settings = lockedSettings,
                streamState = null,
                nowMs = 1_700_000_000_000L,
                currentHour = 12,
                sdkInt = 36,
            )
        assertFalse(
            "Expected Live Update promotion to be disabled when App Lock is on, got $lockedDecision",
            lockedDecision is NotificationDecision.PromotedLiveUpdate,
        )
    }

    @Test
    fun streamRuleIndexMatchesLinearRuleResolutionAcrossAllPrecedenceTiersAndGlobalBlockOverride() {
        val settings = sampleSettings(quietHoursEnabled = false, digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")

        val categoryRule =
            StreamRule("r-cat", null, StreamScopeKind.CATEGORY, "updates", DeliveryMode.SILENT_IN_INBOX, 1.0)
        val domainRule =
            StreamRule("r-dom", null, StreamScopeKind.DOMAIN, "ci.example.com", DeliveryMode.SCHEDULED_DIGEST, 2.0)
        val senderGlobal =
            StreamRule("r-snd-g", null, StreamScopeKind.SENDER, "alerts@ci.example.com", DeliveryMode.INSTANT, 3.0)
        val senderAccount =
            StreamRule("r-snd-a", "acc-1", StreamScopeKind.SENDER, "alerts@ci.example.com", DeliveryMode.SILENT_IN_INBOX, 4.0)
        val streamRule =
            StreamRule("r-str", "acc-1", StreamScopeKind.STREAM, "sender:alerts@ci.example.com", DeliveryMode.INSTANT, 5.0)
        val otherAccountRule =
            StreamRule("r-other", "acc-2", StreamScopeKind.STREAM, "sender:alerts@ci.example.com", DeliveryMode.SILENT_IN_INBOX, 6.0)
        val globalBlockRule =
            StreamRule("r-blk-g", null, StreamScopeKind.SENDER, "  ALERTS@CI.EXAMPLE.COM ", DeliveryMode.BLOCK, 7.0)
        val accountBlockRule =
            StreamRule("r-blk-a2", "acc-2", StreamScopeKind.SENDER, "blocked@other.example", DeliveryMode.BLOCK, 8.0)

        val ruleSets =
            listOf(
                emptyList(),
                listOf(categoryRule, otherAccountRule),
                listOf(categoryRule, domainRule),
                listOf(categoryRule, domainRule, senderGlobal),
                listOf(categoryRule, domainRule, senderGlobal, senderAccount),
                listOf(categoryRule, domainRule, senderGlobal, senderAccount, streamRule, otherAccountRule),
                // Global BLOCK must still win even when an account-scoped non-block SENDER and STREAM rule exist.
                listOf(streamRule, senderAccount, globalBlockRule, domainRule, categoryRule),
                listOf(accountBlockRule, categoryRule),
            )

        val messages =
            listOf(
                sampleMessage(
                    id = "m-auto",
                    accountId = "acc-1",
                    fromEmail = "alerts@ci.example.com",
                    category = Category.UPDATES,
                    streamKey = "sender:alerts@ci.example.com",
                    signals = SendingSignals(automated = true),
                ),
                sampleMessage(
                    id = "m-human",
                    accountId = "acc-1",
                    fromEmail = "alerts@ci.example.com",
                    category = Category.PRIMARY,
                    streamKey = "sender:alerts@ci.example.com",
                    signals = SendingSignals(automated = false),
                ),
                sampleMessage(
                    id = "m-acc2",
                    accountId = "acc-2",
                    fromEmail = "blocked@other.example",
                    category = Category.UPDATES,
                    streamKey = "sender:blocked@other.example",
                    signals = SendingSignals(automated = true),
                ),
                sampleMessage(
                    id = "m-default-auto",
                    accountId = "acc-1",
                    fromEmail = "nobody@unmatched.example",
                    category = Category.PROMOTIONS,
                    streamKey = "sender:nobody@unmatched.example",
                    signals = SendingSignals(automated = true),
                ),
                sampleMessage(
                    id = "m-default-human",
                    accountId = "acc-1",
                    fromEmail = "friend@unmatched.example",
                    category = Category.PRIMARY,
                    streamKey = "sender:friend@unmatched.example",
                    signals = SendingSignals(automated = false),
                ),
            )

        for (rules in ruleSets) {
            val index = StreamRuleIndex.from(rules)
            for (msg in messages) {
                val senderEmail = NotificationPolicy.senderEmailFor(msg.email)
                val canonicalKey = NotificationPolicy.canonicalStreamKey(msg)

                val linearOverride =
                    NotificationPolicy.resolveDeliveryModeOverride(
                        accountId = msg.email.accountId,
                        streamKey = canonicalKey,
                        senderEmail = senderEmail,
                        category = msg.category,
                        rules = rules,
                    )
                val indexedOverride =
                    NotificationPolicy.resolveDeliveryModeOverride(
                        accountId = msg.email.accountId,
                        streamKey = canonicalKey,
                        senderEmail = senderEmail,
                        category = msg.category,
                        ruleIndex = index,
                    )
                assertEquals(
                    "Override mismatch for msg=${msg.email.id} rules=${rules.map { it.id }}",
                    linearOverride,
                    indexedOverride,
                )

                val linearDecision =
                    NotificationPolicy.decideNotification(
                        message = msg,
                        settings = settings,
                        streamState = null,
                        nowMs = nowMs,
                        currentHour = 12,
                        sdkInt = 36,
                        timeZone = utc,
                        streamRules = rules,
                    )
                val indexedDecision =
                    NotificationPolicy.decideNotification(
                        message = msg,
                        settings = settings,
                        streamState = null,
                        nowMs = nowMs,
                        currentHour = 12,
                        sdkInt = 36,
                        timeZone = utc,
                        streamRuleIndex = index,
                    )
                assertEquals(
                    "Decision mismatch for msg=${msg.email.id} rules=${rules.map { it.id }}",
                    linearDecision,
                    indexedDecision,
                )
            }
        }
    }

    @Test
    fun streamRuleIndexRoutingBenchmark_outperformsLinearScanWithIdenticalOutputs() {
        val settings = sampleSettings(quietHoursEnabled = false, digestEnabled = true)
        val nowMs = 1_700_000_000_000L
        val utc = TimeZone.getTimeZone("UTC")
        val ruleCount = 300
        val messageCount = 250

        val rules =
            (1..ruleCount).map { i ->
                when (i % 5) {
                    0 -> {
                        StreamRule(
                            id = "r-block-$i",
                            accountId = if (i % 10 == 0) null else "acc-1",
                            scopeKind = StreamScopeKind.SENDER,
                            scopeValue = "blocked-$i@example.org",
                            deliveryMode = DeliveryMode.BLOCK,
                            updatedAt = i.toDouble(),
                        )
                    }

                    1 -> {
                        StreamRule(
                            id = "r-stream-$i",
                            accountId = "acc-1",
                            scopeKind = StreamScopeKind.STREAM,
                            scopeValue = "list:stream-$i.example.org",
                            deliveryMode = DeliveryMode.SCHEDULED_DIGEST,
                            updatedAt = i.toDouble(),
                        )
                    }

                    2 -> {
                        StreamRule(
                            id = "r-sender-$i",
                            accountId = null,
                            scopeKind = StreamScopeKind.SENDER,
                            scopeValue = "sender-$i@example.org",
                            deliveryMode = DeliveryMode.INSTANT,
                            updatedAt = i.toDouble(),
                        )
                    }

                    3 -> {
                        StreamRule(
                            id = "r-domain-$i",
                            accountId = null,
                            scopeKind = StreamScopeKind.DOMAIN,
                            scopeValue = "domain-$i.example.org",
                            deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                            updatedAt = i.toDouble(),
                        )
                    }

                    else -> {
                        StreamRule(
                            id = "r-other-$i",
                            accountId = "acc-other",
                            scopeKind = StreamScopeKind.STREAM,
                            scopeValue = "list:other-$i.example.org",
                            deliveryMode = DeliveryMode.SILENT_IN_INBOX,
                            updatedAt = i.toDouble(),
                        )
                    }
                }
            }

        val messages =
            (1..messageCount).map { i ->
                when (i % 4) {
                    0 -> {
                        sampleMessage(
                            id = "bench-$i",
                            accountId = "acc-1",
                            fromEmail = "blocked-${((i * 5) % ruleCount).coerceAtLeast(5)}@example.org",
                            streamKey = "list:stream-$i.example.org",
                        )
                    }

                    1 -> {
                        sampleMessage(
                            id = "bench-$i",
                            accountId = "acc-1",
                            fromEmail = "bot-$i@domain-${((i % 50) * 5 + 3).coerceAtMost(ruleCount)}.example.org",
                            streamKey = "list:unmatched-$i.example.org",
                        )
                    }

                    2 -> {
                        sampleMessage(
                            id = "bench-$i",
                            accountId = "acc-1",
                            fromEmail = "sender-${((i % 50) * 5 + 2).coerceAtMost(ruleCount)}@example.org",
                            streamKey = "list:unmatched-$i.example.org",
                        )
                    }

                    else -> {
                        sampleMessage(
                            id = "bench-$i",
                            accountId = "acc-1",
                            fromEmail = "unmatched-$i@nowhere.example.org",
                            streamKey = "list:unmatched-$i.example.org",
                        )
                    }
                }
            }

        // Warm up JIT.
        repeat(5) {
            val warmupIndex = StreamRuleIndex.from(rules)
            for (msg in messages) {
                NotificationPolicy.decideNotification(
                    message = msg,
                    settings = settings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 12,
                    sdkInt = 36,
                    timeZone = utc,
                    streamRules = rules,
                )
                NotificationPolicy.decideNotification(
                    message = msg,
                    settings = settings,
                    streamState = null,
                    nowMs = nowMs,
                    currentHour = 12,
                    sdkInt = 36,
                    timeZone = utc,
                    streamRuleIndex = warmupIndex,
                )
            }
        }

        val iterations = 10
        lateinit var linearOutputs: List<NotificationDecision>
        val linearStart = System.nanoTime()
        repeat(iterations) {
            linearOutputs =
                messages.map { msg ->
                    NotificationPolicy.decideNotification(
                        message = msg,
                        settings = settings,
                        streamState = null,
                        nowMs = nowMs,
                        currentHour = 12,
                        sdkInt = 36,
                        timeZone = utc,
                        streamRules = rules,
                    )
                }
        }
        val linearNanos = System.nanoTime() - linearStart

        lateinit var indexedOutputs: List<NotificationDecision>
        val indexedStart = System.nanoTime()
        repeat(iterations) {
            val index = StreamRuleIndex.from(rules)
            indexedOutputs =
                messages.map { msg ->
                    NotificationPolicy.decideNotification(
                        message = msg,
                        settings = settings,
                        streamState = null,
                        nowMs = nowMs,
                        currentHour = 12,
                        sdkInt = 36,
                        timeZone = utc,
                        streamRuleIndex = index,
                    )
                }
        }
        val indexedNanos = System.nanoTime() - indexedStart

        assertEquals(linearOutputs, indexedOutputs)
        assertTrue(
            "Expected indexed routing (${indexedNanos / 1_000_000.0} ms) to be faster than linear scan (${linearNanos / 1_000_000.0} ms)",
            indexedNanos < linearNanos,
        )
    }

    @Test
    fun mutedThreadIsSuppressedSilentlyEvenForPrimaryOrUrgentBypassSignals() {
        val settings = sampleSettings()
        val msg =
            sampleMessage(
                id = "muted-1",
                fromEmail = "teammate@example.org",
                category = Category.PRIMARY,
                signals = SendingSignals(automated = false),
                isMuted = true,
                bypassSignals = BypassSignals(otpCode = true),
            )

        val decision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                nowMs = 1_700_000_000_000L,
                currentHour = 12,
                sdkInt = 36,
            )

        assertTrue("Expected SuppressSilent for muted thread, got $decision", decision is NotificationDecision.SuppressSilent)
        assertEquals("thread_muted", (decision as NotificationDecision.SuppressSilent).reason)
    }

    @Test
    fun blockedSenderPrecedesMutedThreadSuppression() {
        val settings = sampleSettings()
        val msg =
            sampleMessage(
                id = "blocked-muted-1",
                fromEmail = "spammer@example.org",
                category = Category.PRIMARY,
                signals = SendingSignals(automated = false),
                isMuted = true,
            )
        val blockRule =
            StreamRule(
                id = "rule-1",
                accountId = "acc-1",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "spammer@example.org",
                deliveryMode = DeliveryMode.BLOCK,
                updatedAt = 1_700_000_000.0,
            )

        val decision =
            NotificationPolicy.decideNotification(
                message = msg,
                settings = settings,
                streamState = null,
                nowMs = 1_700_000_000_000L,
                currentHour = 12,
                sdkInt = 36,
                streamRules = listOf(blockRule),
            )

        assertTrue("Expected SuppressSilent, got $decision", decision is NotificationDecision.SuppressSilent)
        assertEquals("sender_blocked", (decision as NotificationDecision.SuppressSilent).reason)
    }
}
