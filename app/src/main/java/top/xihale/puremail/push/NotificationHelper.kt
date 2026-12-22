package top.xihale.puremail.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import top.xihale.puremail.MainActivity
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.DeliveryMode
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.StreamRule
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.PickupCodeExtractor
import top.xihale.puremail.util.ScheduleExtractor
import top.xihale.puremail.util.VerificationCodeExtractor
import java.util.Calendar

/**
 * Manages Android notification channels and rich new-mail / reminder notifications
 * with per-account InboxStyle grouping, direct inline Reply (RemoteInput),
 * Mark Read & Archive quick actions, lock-screen privacy redaction, and quiet hours.
 */
class NotificationHelper(private val context: Context) {

    private val appContext = context.applicationContext
    private val notificationManager: NotificationManager =
        appContext.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        val newMailChannel = NotificationChannel(
            CHANNEL_NEW_MAIL,
            appContext.getString(R.string.channel_new_mail_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.channel_new_mail_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
        }

        val pushServiceChannel = NotificationChannel(
            CHANNEL_PUSH_SERVICE,
            PushPreferences.channelName(appContext),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = appContext.getString(R.string.channel_push_service_description)
            setShowBadge(false)
        }

        val remindersChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            appContext.getString(R.string.channel_reminders_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.channel_reminders_description)
            setShowBadge(true)
        }

        val otpLiveUpdatesChannel = NotificationChannel(
            CHANNEL_OTP_LIVE_UPDATES,
            appContext.getString(R.string.channel_otp_live_updates_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.channel_otp_live_updates_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
        }

        val pickupLiveUpdatesChannel = NotificationChannel(
            CHANNEL_PICKUP_LIVE_UPDATES,
            appContext.getString(R.string.channel_pickup_live_updates_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.channel_pickup_live_updates_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
        }

        val scheduleLiveUpdatesChannel = NotificationChannel(
            CHANNEL_SCHEDULE_LIVE_UPDATES,
            appContext.getString(R.string.channel_schedule_live_updates_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.channel_schedule_live_updates_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            setShowBadge(true)
        }

        val progressLiveUpdatesChannel = NotificationChannel(
            CHANNEL_PROGRESS_LIVE_UPDATES,
            appContext.getString(R.string.channel_progress_live_updates_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.channel_progress_live_updates_description)
            setShowBadge(false)
        }

        notificationManager.createNotificationChannels(
            listOf(
                newMailChannel,
                pushServiceChannel,
                remindersChannel,
                otpLiveUpdatesChannel,
                pickupLiveUpdatesChannel,
                scheduleLiveUpdatesChannel,
                progressLiveUpdatesChannel,
            ),
        )
    }

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    fun notifyNewMail(
        messages: List<NewMessage>,
        accounts: Map<String, Account>,
        settings: UserSettings,
        streamRules: List<StreamRule> = emptyList(),
        currentHour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
    ) {
        if (!settings.notificationsEnabled || !hasNotificationPermission()) {
            Log.w(
                TAG,
                "Skipping ${messages.size} new mail notification(s): " +
                    "enabled=${settings.notificationsEnabled}, permission=${hasNotificationPermission()}",
            )
            return
        }
        ensureChannels()

        val eligible = messages.filter { msg ->
            NotificationPolicy.shouldNotifyMessage(msg, settings, streamRules)
        }
        if (eligible.isEmpty()) {
            Log.i(
                TAG,
                "Filtered out all ${messages.size} new mail(s) by cadence/category/silence policy " +
                    "(categories=${messages.map { it.category }}, allowed=${settings.notificationCategories})",
            )
            return
        }
        Log.i(TAG, "Posting ${eligible.size} new mail notification(s)")

        val silent = NotificationPolicy.isSilentNow(settings, currentHour)
        val grouped: Map<String, List<NewMessage>> = if (settings.notificationGroupByAccount) {
            eligible.groupBy { it.email.accountId }
        } else {
            mapOf(GROUP_NEW_MAIL to eligible)
        }

        for ((groupId, groupMessages) in grouped) {
            val isPerAccount = settings.notificationGroupByAccount
            val groupKey = NotificationPolicy.groupKeyForAccount(groupId, isPerAccount)
            val account = if (isPerAccount) accounts[groupId] else null

            val nonPromotedMessages = mutableListOf<NewMessage>()
            for (message in groupMessages) {
                val promoted = postMessageNotification(
                    message = message,
                    account = accounts[message.email.accountId],
                    settings = settings,
                    groupKey = groupKey,
                    silent = silent,
                    unreadCount = groupMessages.size,
                )
                if (!promoted) {
                    nonPromotedMessages.add(message)
                }
            }

            if (nonPromotedMessages.size > 1) {
                postGroupSummaryNotification(
                    groupKey = groupKey,
                    summaryId = NotificationPolicy.summaryNotificationIdForAccount(groupId, isPerAccount),
                    messages = nonPromotedMessages,
                    account = account,
                    settings = settings,
                    streamRules = streamRules,
                    silent = silent,
                )
            }
        }
    }

    private fun postMessageNotification(
        message: NewMessage,
        account: Account?,
        settings: UserSettings,
        groupKey: String,
        silent: Boolean,
        unreadCount: Int,
    ): Boolean {
        val email = message.email
        val firstFrom = email.from.firstOrNull()
        val sender = firstFrom?.let { addr ->
            addr.name?.takeIf { it.isNotBlank() } ?: addr.email
        } ?: appContext.getString(R.string.unknown_sender)
        val replyAddress = (email.replyTo.firstOrNull() ?: firstFrom)
        val subject = email.subject?.takeIf { it.isNotBlank() }
            ?: appContext.getString(R.string.no_subject)
        val preview = email.preview?.takeIf { it.isNotBlank() } ?: ""
        val extractedOtp = VerificationCodeExtractor.extract(
            subject = email.subject,
            text = preview,
        )
        val extractedPickup = if (extractedOtp == null) {
            PickupCodeExtractor.extract(
                subject = email.subject,
                text = preview,
            )
        } else {
            null
        }
        val nowMs = System.currentTimeMillis()
        val extractedSchedule = if (extractedOtp == null && extractedPickup == null) {
            ScheduleExtractor.extract(
                subject = email.subject,
                text = preview,
                nowMillis = nowMs,
            )
        } else {
            null
        }

        val promoteOtpLiveUpdate = extractedOtp != null && LiveUpdatePolicy.shouldPromoteOtp(
            settings = settings,
            otpCode = extractedOtp.code,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val promotePickupLiveUpdate = extractedPickup != null && LiveUpdatePolicy.shouldPromotePickupCode(
            settings = settings,
            pickupCode = extractedPickup.code,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val promoteScheduleLiveUpdate = extractedSchedule != null && LiveUpdatePolicy.shouldPromoteSchedule(
            settings = settings,
            eventTimeMillis = extractedSchedule.eventTimeMillis,
            nowMillis = nowMs,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val isPromoted = promoteOtpLiveUpdate || promotePickupLiveUpdate || promoteScheduleLiveUpdate
        val notificationId = when {
            promoteOtpLiveUpdate -> OTP_LIVE_UPDATE_NOTIFICATION_ID
            promotePickupLiveUpdate -> PICKUP_LIVE_UPDATE_NOTIFICATION_ID
            promoteScheduleLiveUpdate -> SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID
            else -> notificationIdForEmail(email.id)
        }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_OPEN_THREAD
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THREAD_ID, email.threadId)
            putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
            putExtra(EXTRA_EMAIL_ID, email.id)
        }
        val openPending = PendingIntent.getActivity(
            appContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val subjectContainsOtp = extractedOtp != null &&
            LiveUpdatePolicy.containsOtpCode(subject, extractedOtp.code)
        val subjectContainsPickup = extractedPickup != null &&
            LiveUpdatePolicy.containsOtpCode(subject, extractedPickup.code)
        val contentText = when {
            extractedOtp != null && !subjectContainsOtp ->
                appContext.getString(R.string.notif_otp_content_text, extractedOtp.code, subject)
            extractedPickup != null && !subjectContainsPickup -> {
                if (!extractedPickup.stationHint.isNullOrBlank()) {
                    appContext.getString(
                        R.string.notif_pickup_content_text_station,
                        extractedPickup.code,
                        extractedPickup.stationHint,
                    )
                } else {
                    appContext.getString(R.string.notif_pickup_content_text, extractedPickup.code, subject)
                }
            }
            else -> subject
        }
        val bigText = buildString {
            if (extractedOtp != null && (!subjectContainsOtp || !extractedOtp.expiryHint.isNullOrBlank())) {
                append(appContext.getString(R.string.notif_otp_prefix))
                append(extractedOtp.code)
                if (!extractedOtp.expiryHint.isNullOrBlank()) {
                    append(" (")
                    append(extractedOtp.expiryHint)
                    append(")")
                }
                append('\n')
            } else if (extractedPickup != null && (!subjectContainsPickup || !extractedPickup.stationHint.isNullOrBlank())) {
                append(appContext.getString(R.string.notif_pickup_prefix))
                append(extractedPickup.code)
                if (!extractedPickup.stationHint.isNullOrBlank()) {
                    append(" · ")
                    append(extractedPickup.stationHint)
                }
                append('\n')
            }
            append(subject)
            if (preview.isNotEmpty()) {
                append('\n')
                append(preview)
            }
        }
        val channelId = when {
            promoteOtpLiveUpdate -> CHANNEL_OTP_LIVE_UPDATES
            promotePickupLiveUpdate -> CHANNEL_PICKUP_LIVE_UPDATES
            promoteScheduleLiveUpdate -> CHANNEL_SCHEDULE_LIVE_UPDATES
            else -> CHANNEL_NEW_MAIL
        }
        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(sender)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setPriority(
                if (isPromoted) NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_DEFAULT,
            )
            .setNumber(if (isPromoted) 1 else unreadCount)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(openPending)

        when {
            promoteOtpLiveUpdate && extractedOtp != null -> {
                val timeoutMs = LiveUpdatePolicy.parseExpiryDurationMillis(extractedOtp.expiryHint)
                val shortChip = LiveUpdatePolicy.formatShortCriticalText(extractedOtp.code)
                builder
                    .setOngoing(true)
                    .setRequestPromotedOngoing(true)
                    .setShortCriticalText(shortChip)
                    .setTimeoutAfter(timeoutMs)
                    .setWhen(nowMs + timeoutMs)
                    .setShowWhen(true)
                    .setGroupSummary(false)
            }
            promotePickupLiveUpdate && extractedPickup != null -> {
                val shortChip = LiveUpdatePolicy.formatShortCriticalText(extractedPickup.code)
                builder
                    .setOngoing(true)
                    .setRequestPromotedOngoing(true)
                    .setShortCriticalText(shortChip)
                    .setTimeoutAfter(LiveUpdatePolicy.DEFAULT_PICKUP_TIMEOUT_MS)
                    .setShowWhen(true)
                    .setGroupSummary(false)
            }
            promoteScheduleLiveUpdate && extractedSchedule != null -> {
                val timeoutMs = LiveUpdatePolicy.scheduleTimeoutMillis(extractedSchedule.eventTimeMillis, nowMs)
                builder
                    .setOngoing(true)
                    .setRequestPromotedOngoing(true)
                    .setWhen(extractedSchedule.eventTimeMillis)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setShowWhen(true)
                    .setTimeoutAfter(timeoutMs)
                    .setGroupSummary(false)
            }
            else -> builder.setGroup(groupKey)
        }

        if (account != null) {
            builder.setSubText(account.email)
        }

        if (settings.notificationPrivacyHideContent) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedNotification(count = 1))
        }

        if (extractedOtp != null) {
            val copyOtpIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_COPY_OTP
                putExtra(EXTRA_EMAIL_ID, email.id)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_VERIFICATION_CODE, extractedOtp.code)
            }
            val copyOtpPending = PendingIntent.getBroadcast(
                appContext,
                notificationId + 4,
                copyOtpIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                0,
                appContext.getString(R.string.notif_action_copy_otp, extractedOtp.code),
                copyOtpPending,
            )
        } else if (extractedPickup != null) {
            val copyPickupIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_COPY_OTP
                putExtra(EXTRA_EMAIL_ID, email.id)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_VERIFICATION_CODE, extractedPickup.code)
            }
            val copyPickupPending = PendingIntent.getBroadcast(
                appContext,
                notificationId + 4,
                copyPickupIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                0,
                appContext.getString(R.string.notif_action_copy_pickup, extractedPickup.code),
                copyPickupPending,
            )
        }

        if (settings.notificationShowQuickActions) {
            val markReadIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MARK_READ
                putExtra(EXTRA_EMAIL_ID, email.id)
                putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
            val markReadPending = PendingIntent.getBroadcast(
                appContext,
                notificationId + 1,
                markReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val archiveIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_ARCHIVE
                putExtra(EXTRA_EMAIL_ID, email.id)
                putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
            val archivePending = PendingIntent.getBroadcast(
                appContext,
                notificationId + 2,
                archiveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            if (extractedOtp == null) {
                val inlineReplyIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_INLINE_REPLY
                    putExtra(EXTRA_EMAIL_ID, email.id)
                    putExtra(EXTRA_THREAD_ID, email.threadId)
                    putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                    putExtra(EXTRA_ACCOUNT_ID, email.accountId)
                    putExtra(EXTRA_SENDER_EMAIL, replyAddress?.email)
                    putExtra(EXTRA_SENDER_NAME, replyAddress?.name)
                    putExtra(EXTRA_SUBJECT, email.subject)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                }
                val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
                val inlineReplyPending = PendingIntent.getBroadcast(
                    appContext,
                    notificationId + 3,
                    inlineReplyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
                )

                val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
                    .setLabel(appContext.getString(R.string.inline_reply_hint))
                    .build()

                val replyAction = NotificationCompat.Action.Builder(
                    0,
                    appContext.getString(R.string.action_reply),
                    inlineReplyPending,
                )
                    .addRemoteInput(remoteInput)
                    .setAllowGeneratedReplies(true)
                    .build()

                builder.addAction(replyAction)
            }

            builder
                .addAction(0, appContext.getString(R.string.action_mark_read), markReadPending)
                .addAction(0, appContext.getString(R.string.action_archive), archivePending)
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, if (isPromoted) 1 else unreadCount)
        if (isPromoted) {
            when {
                promoteOtpLiveUpdate -> activeOtpEmailId = email.id
                promotePickupLiveUpdate -> activePickupEmailId = email.id
                promoteScheduleLiveUpdate -> activeScheduleEmailId = email.id
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val kind = when {
                    promoteOtpLiveUpdate -> "otp"
                    promotePickupLiveUpdate -> "pickup"
                    else -> "schedule"
                }
                Log.d(
                    TAG,
                    "Live Update ($kind) promotion: promotable=${notification.hasPromotableCharacteristics()}, " +
                        "canPostPromoted=${canPostPromotedNotifications(appContext)}",
                )
            }
        }
        notificationManager.notify(notificationId, notification)
        return isPromoted
    }

    private fun postGroupSummaryNotification(
        groupKey: String,
        summaryId: Int,
        messages: List<NewMessage>,
        account: Account?,
        settings: UserSettings,
        streamRules: List<StreamRule>,
        silent: Boolean,
    ) {
        val appName = appContext.getString(R.string.app_name)
        val summaryTitle = account?.displayName?.takeIf { it.isNotBlank() }
            ?: account?.email
            ?: appName
        val summaryText = appContext.getString(R.string.notif_summary_new_messages, messages.size)

        val inboxStyle = NotificationCompat.InboxStyle()
            .setBigContentTitle(summaryTitle)
            .setSummaryText(account?.email ?: summaryText)

        for (msg in messages.take(6)) {
            val sender = msg.email.from.firstOrNull()?.let { addr ->
                addr.name?.takeIf { it.isNotBlank() } ?: addr.email
            } ?: appContext.getString(R.string.unknown_sender)
            val subject = msg.email.subject?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.no_subject)
            inboxStyle.addLine("$sender: $subject")
        }

        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPending = PendingIntent.getActivity(
            appContext,
            summaryId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(appContext, CHANNEL_NEW_MAIL)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(summaryTitle)
            .setContentText(summaryText)
            .setStyle(inboxStyle)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setGroup(groupKey)
            .setGroupSummary(true)
            .setNumber(messages.size)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(openAppPending)

        if (account != null) {
            builder.setSubText(account.email)
        }

        if (settings.notificationPrivacyHideContent) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedNotification(count = messages.size))
        }

        // Attach burst stream actions (Digest stream & Mark all read) for BurstCoalesced bursts.
        val coalescedMessages = messages.filter { msg ->
            NotificationPolicy.resolveDeliveryMode(msg, streamRules) == DeliveryMode.BURST_COALESCED
        }
        val burstMessages = if (coalescedMessages.isNotEmpty()) coalescedMessages else messages
        val dominantStream = burstMessages
            .mapNotNull { msg -> NotificationPolicy.streamKeyFor(msg.email)?.let { it to msg } }
            .groupBy({ it.first }, { it.second })
            .maxByOrNull { it.value.size }

        if (settings.notificationShowQuickActions && dominantStream != null) {
            val (streamKey, streamMsgs) = dominantStream
            val streamAccountId = streamMsgs.firstOrNull()?.email?.accountId ?: account?.id
            val unreadEmailIds = streamMsgs
                .filter { !it.email.isSeen }
                .map { it.email.id }
                .ifEmpty { streamMsgs.map { it.email.id } }
                .toTypedArray()

            val digestIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_DIGEST_STREAM
                putExtra(EXTRA_ACCOUNT_ID, streamAccountId)
                putExtra(EXTRA_STREAM_KEY, streamKey)
                putExtra(EXTRA_STREAM_EMAIL_IDS, unreadEmailIds)
                putExtra(EXTRA_NOTIFICATION_ID, summaryId)
            }
            val digestPending = PendingIntent.getBroadcast(
                appContext,
                summaryId + 10,
                digestIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                0,
                appContext.getString(R.string.notif_action_digest_stream),
                digestPending,
            )

            val markStreamReadIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MARK_STREAM_READ
                putExtra(EXTRA_ACCOUNT_ID, streamAccountId)
                putExtra(EXTRA_STREAM_KEY, streamKey)
                putExtra(EXTRA_STREAM_EMAIL_IDS, unreadEmailIds)
                putExtra(EXTRA_NOTIFICATION_ID, summaryId)
            }
            val markStreamReadPending = PendingIntent.getBroadcast(
                appContext,
                summaryId + 11,
                markStreamReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                0,
                appContext.getString(R.string.notif_action_mark_stream_read),
                markStreamReadPending,
            )
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, messages.size)
        notificationManager.notify(summaryId, notification)
    }

    private fun buildPublicRedactedNotification(count: Int): Notification {
        val appName = appContext.getString(R.string.app_name)
        val redactedText = if (count <= 1) {
            appContext.getString(R.string.notif_redacted_single)
        } else {
            appContext.getString(R.string.notif_redacted_multiple, count)
        }
        return NotificationCompat.Builder(appContext, CHANNEL_NEW_MAIL)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(NotificationPolicy.redactedTitle(appName))
            .setContentText(redactedText)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .build()
    }

    fun notifyReminder(
        threadId: String,
        mailboxId: String,
        subject: String,
        sender: String,
        settings: UserSettings = UserSettings(),
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val promoteReminder = LiveUpdatePolicy.shouldPromoteReminder(
            settings = settings,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val notificationId = if (promoteReminder) {
            REMINDER_LIVE_UPDATE_NOTIFICATION_ID
        } else {
            notificationIdForReminder(threadId)
        }
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_OPEN_THREAD
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THREAD_ID, threadId)
            putExtra(EXTRA_MAILBOX_ID, mailboxId)
        }
        val openPending = PendingIntent.getActivity(
            appContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val resolvedSubject = subject.ifBlank { appContext.getString(R.string.no_subject) }
        val builder = NotificationCompat.Builder(appContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(appContext.getString(R.string.notif_reminder_title, sender))
            .setContentText(resolvedSubject)
            .setStyle(NotificationCompat.BigTextStyle().bigText(resolvedSubject))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setNumber(1)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setAutoCancel(true)
            .setContentIntent(openPending)

        if (promoteReminder) {
            builder
                .setOngoing(true)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(appContext.getString(R.string.notif_reminder_chip))
                .setTimeoutAfter(LiveUpdatePolicy.DEFAULT_REMINDER_TIMEOUT_MS)
                .setGroupSummary(false)
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, 1)
        if (promoteReminder && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            Log.d(
                TAG,
                "Live Update (reminder) promotion: promotable=${notification.hasPromotableCharacteristics()}, " +
                    "canPostPromoted=${canPostPromotedNotifications(appContext)}",
            )
        }
        notificationManager.notify(notificationId, notification)
    }

    /**
     * Applies Xiaomi MIUI / HyperOS launcher badge count when `extraNotification.setMessageCount`
     * is available on the platform [Notification] instance. Safe no-op on other OEMs.
     */
    private fun applyLauncherBadgeCount(notification: Notification, count: Int) {
        val normalized = count.coerceAtLeast(0)
        runCatching {
            val field = notification.javaClass.getDeclaredField("extraNotification")
            val extraNotification = field.get(notification) ?: return
            val method = extraNotification.javaClass.getDeclaredMethod("setMessageCount", Int::class.javaPrimitiveType)
            method.invoke(extraNotification, normalized)
        }
    }

    /**
     * Posts or updates a progress-centric Live Update notification (e.g. attachment download
     * or background mail send queue) using Android 16+ [NotificationCompat.ProgressStyle].
     */
    fun postProgressLiveUpdate(
        title: String,
        text: String,
        progress: Int,
        max: Int,
        shortText: String? = null,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val safeMax = max.coerceAtLeast(1)
        val safeProgress = progress.coerceIn(0, safeMax)
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            appContext,
            PROGRESS_LIVE_UPDATE_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val progressStyle = NotificationCompat.ProgressStyle()
            .setProgress(safeProgress)
            .setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(safeMax)))
            .setStyledByProgress(true)

        val builder = NotificationCompat.Builder(appContext, CHANNEL_PROGRESS_LIVE_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(progressStyle)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(true)
            .setGroupSummary(false)
            .setContentIntent(openPending)

        if (!shortText.isNullOrBlank()) {
            builder.setShortCriticalText(LiveUpdatePolicy.formatShortCriticalText(shortText))
        }

        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            Log.d(
                TAG,
                "Live Update (progress) promotion: promotable=${notification.hasPromotableCharacteristics()}, " +
                    "canPostPromoted=${canPostPromotedNotifications(appContext)}",
            )
        }
        notificationManager.notify(PROGRESS_LIVE_UPDATE_NOTIFICATION_ID, notification)
    }

    fun cancelProgressLiveUpdate() {
        notificationManager.cancel(PROGRESS_LIVE_UPDATE_NOTIFICATION_ID)
    }

    fun cancelNotification(notificationId: Int) {
        when (notificationId) {
            OTP_LIVE_UPDATE_NOTIFICATION_ID -> activeOtpEmailId = null
            PICKUP_LIVE_UPDATE_NOTIFICATION_ID -> activePickupEmailId = null
            SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID -> activeScheduleEmailId = null
        }
        notificationManager.cancel(notificationId)
    }

    fun cancelEmailNotification(emailId: String) {
        notificationManager.cancel(notificationIdForEmail(emailId))
        if (activeOtpEmailId == emailId) {
            activeOtpEmailId = null
            notificationManager.cancel(OTP_LIVE_UPDATE_NOTIFICATION_ID)
        }
        if (activePickupEmailId == emailId) {
            activePickupEmailId = null
            notificationManager.cancel(PICKUP_LIVE_UPDATE_NOTIFICATION_ID)
        }
        if (activeScheduleEmailId == emailId) {
            activeScheduleEmailId = null
            notificationManager.cancel(SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID)
        }
    }

    companion object {
        private const val TAG = "NotificationHelper"
        const val CHANNEL_NEW_MAIL = "new-mail"
        const val CHANNEL_PUSH_SERVICE = "push-service"
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_OTP_LIVE_UPDATES = "otp-live-updates"
        const val CHANNEL_PICKUP_LIVE_UPDATES = "pickup-live-updates"
        const val CHANNEL_SCHEDULE_LIVE_UPDATES = "schedule-live-updates"
        const val CHANNEL_PROGRESS_LIVE_UPDATES = "progress-live-updates"

        const val GROUP_NEW_MAIL = "top.xihale.puremail.NEW_MAIL"
        const val SUMMARY_NOTIFICATION_ID = 2000
        const val OTP_LIVE_UPDATE_NOTIFICATION_ID = 4000
        const val REMINDER_LIVE_UPDATE_NOTIFICATION_ID = 4001
        const val PICKUP_LIVE_UPDATE_NOTIFICATION_ID = 4002
        const val SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID = 4003
        const val PROGRESS_LIVE_UPDATE_NOTIFICATION_ID = 4004

        @Volatile
        private var activeOtpEmailId: String? = null

        @Volatile
        private var activePickupEmailId: String? = null

        @Volatile
        private var activeScheduleEmailId: String? = null

        const val KEY_TEXT_REPLY = "key_text_reply"

        const val ACTION_OPEN_THREAD = "top.xihale.puremail.ACTION_OPEN_THREAD"
        const val ACTION_REPLY_EMAIL = "top.xihale.puremail.ACTION_REPLY_EMAIL"

        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_MAILBOX_ID = "extra_mailbox_id"
        const val EXTRA_EMAIL_ID = "extra_email_id"
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
        const val EXTRA_SENDER_EMAIL = "extra_sender_email"
        const val EXTRA_SENDER_NAME = "extra_sender_name"
        const val EXTRA_SUBJECT = "extra_subject"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_VERIFICATION_CODE = "extra_verification_code"
        const val EXTRA_STREAM_KEY = "extra_stream_key"
        const val EXTRA_STREAM_EMAIL_IDS = "extra_stream_email_ids"

        fun notificationIdForEmail(emailId: String): Int =
            10_000 + (emailId.hashCode() and 0x7FFF)

        fun notificationIdForReminder(threadId: String): Int =
            50_000 + (threadId.hashCode() and 0x7FFF)
    }
}
