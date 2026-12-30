package top.xihale.puremail.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import top.xihale.puremail.MainActivity
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.DigestItem
import top.xihale.puremail.core.DueReminder
import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.ReminderKind
import top.xihale.puremail.data.NotificationTriageAction
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.PickupCodeExtractor
import top.xihale.puremail.util.ScheduleExtractor
import top.xihale.puremail.util.VerificationCodeExtractor
import java.time.LocalTime

/**
 * Manages Android notification channels and rich new-mail notifications
 * with per-account InboxStyle grouping, direct inline Reply (RemoteInput),
 * Mark Read & Archive quick actions, lock-screen privacy redaction, and quiet hours.
 */
class NotificationHelper(
    private val context: Context,
) {
    private val appContext = context.applicationContext
    private val notificationManager: NotificationManager =
        appContext.getSystemService(NotificationManager::class.java)

    fun ensureChannels(includeLegacyCategoryChannels: Boolean = !hasConnectedAccountChannels()) {
        val newMailChannel =
            NotificationChannel(
                CHANNEL_NEW_MAIL,
                appContext.getString(R.string.channel_new_mail_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = appContext.getString(R.string.channel_new_mail_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val pushServiceChannel =
            NotificationChannel(
                CHANNEL_PUSH_SERVICE,
                appContext.getString(R.string.channel_push_service_name),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = appContext.getString(R.string.channel_push_service_description)
                setShowBadge(false)
            }

        val otpLiveUpdatesChannel =
            NotificationChannel(
                CHANNEL_OTP_LIVE_UPDATES,
                appContext.getString(R.string.channel_otp_live_updates_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.channel_otp_live_updates_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val pickupLiveUpdatesChannel =
            NotificationChannel(
                CHANNEL_PICKUP_LIVE_UPDATES,
                appContext.getString(R.string.channel_pickup_live_updates_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.channel_pickup_live_updates_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val scheduleLiveUpdatesChannel =
            NotificationChannel(
                CHANNEL_SCHEDULE_LIVE_UPDATES,
                appContext.getString(R.string.channel_schedule_live_updates_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.channel_schedule_live_updates_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val digestChannel =
            NotificationChannel(
                CHANNEL_DIGEST,
                appContext.getString(R.string.channel_digest_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = appContext.getString(R.string.channel_digest_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val sendFailuresChannel =
            NotificationChannel(
                CHANNEL_SEND_FAILURES,
                appContext.getString(R.string.channel_send_failures_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.channel_send_failures_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val remindersChannel =
            NotificationChannel(
                CHANNEL_REMINDERS,
                appContext.getString(R.string.channel_reminders_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = appContext.getString(R.string.channel_reminders_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            }

        val channels =
            buildList {
                add(newMailChannel)
                if (includeLegacyCategoryChannels) {
                    add(
                        NotificationChannel(
                            CHANNEL_NEW_MAIL_PRIMARY,
                            appContext.getString(R.string.channel_new_mail_primary_name),
                            NotificationManager.IMPORTANCE_HIGH,
                        ).apply {
                            description = appContext.getString(R.string.channel_new_mail_primary_description)
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                            setShowBadge(true)
                        },
                    )
                    add(
                        NotificationChannel(
                            CHANNEL_NEW_MAIL_TRANSACTIONS,
                            appContext.getString(R.string.channel_new_mail_transactions_name),
                            NotificationManager.IMPORTANCE_DEFAULT,
                        ).apply {
                            description = appContext.getString(R.string.channel_new_mail_transactions_description)
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                            setShowBadge(true)
                        },
                    )
                    add(
                        NotificationChannel(
                            CHANNEL_NEW_MAIL_UPDATES,
                            appContext.getString(R.string.channel_new_mail_updates_name),
                            NotificationManager.IMPORTANCE_LOW,
                        ).apply {
                            description = appContext.getString(R.string.channel_new_mail_updates_description)
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                            setShowBadge(true)
                        },
                    )
                    add(
                        NotificationChannel(
                            CHANNEL_NEW_MAIL_PROMOTIONS,
                            appContext.getString(R.string.channel_new_mail_promotions_name),
                            NotificationManager.IMPORTANCE_LOW,
                        ).apply {
                            description = appContext.getString(R.string.channel_new_mail_promotions_description)
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                            setShowBadge(false)
                        },
                    )
                }
                add(sendFailuresChannel)
                add(remindersChannel)
                add(pushServiceChannel)
                add(otpLiveUpdatesChannel)
                add(pickupLiveUpdatesChannel)
                add(scheduleLiveUpdatesChannel)
                add(digestChannel)
            }

        notificationManager.createNotificationChannels(channels)
    }

    private fun hasConnectedAccountChannels(): Boolean =
        runCatching {
            notificationManager.notificationChannels.any { it.id.startsWith(ACCOUNT_CHANNEL_PREFIX) }
        }.getOrDefault(false)

    /**
     * Synchronizes Android [NotificationChannelGroup] and per-account category [NotificationChannel]
     * entries with the current list of connected [accounts], updating renamed group labels in place
     * and deleting orphaned channels/groups for removed accounts as well as unused legacy global
     * category channels once connected accounts are present.
     */
    fun syncAccountChannels(accounts: Collection<Account>) {
        val hasConnectedAccounts = accounts.any { it.id.isNotBlank() }
        ensureChannels(includeLegacyCategoryChannels = !hasConnectedAccounts)
        val existingGroupIds =
            runCatching {
                notificationManager.notificationChannelGroups.mapTo(HashSet()) { it.id }
            }.getOrDefault(emptySet())
        val existingChannelIds =
            runCatching {
                notificationManager.notificationChannels.mapTo(HashSet()) { it.id }
            }.getOrDefault(emptySet())
        val plan =
            computeAccountChannelSyncPlan(
                accounts = accounts,
                existingGroupIds = existingGroupIds,
                existingChannelIds = existingChannelIds,
            )
        applyAccountChannelSpecs(plan.groupsToUpsert, plan.channelsToUpsert)
        for (channelId in plan.channelIdsToDelete) {
            runCatching { notificationManager.deleteNotificationChannel(channelId) }
        }
        for (groupId in plan.groupIdsToDelete) {
            runCatching { notificationManager.deleteNotificationChannelGroup(groupId) }
        }
    }

    /**
     * Ensures the [NotificationChannelGroup] and four category [NotificationChannel] entries exist
     * and are up to date for a single [account] without pruning other accounts' channels.
     */
    fun ensureAccountChannels(account: Account) {
        if (account.id.isBlank()) return
        ensureChannels(includeLegacyCategoryChannels = false)
        val plan = computeAccountChannelSyncPlan(accounts = listOf(account))
        applyAccountChannelSpecs(plan.groupsToUpsert, plan.channelsToUpsert)
    }

    /**
     * Deletes the [NotificationChannelGroup] and all four category [NotificationChannel] entries
     * belonging to [accountId].
     */
    fun deleteAccountChannels(accountId: String) {
        if (accountId.isBlank()) return
        for (category in Category.entries) {
            runCatching {
                notificationManager.deleteNotificationChannel(channelIdForAccountCategory(accountId, category))
            }
        }
        runCatching {
            notificationManager.deleteNotificationChannelGroup(accountChannelGroupId(accountId))
        }
    }

    private fun applyAccountChannelSpecs(
        groups: List<AccountChannelGroupSpec>,
        channels: List<AccountChannelSpec>,
    ) {
        if (groups.isNotEmpty()) {
            runCatching {
                notificationManager.createNotificationChannelGroups(
                    groups.map { spec -> NotificationChannelGroup(spec.id, spec.name) },
                )
            }
        }
        if (channels.isNotEmpty()) {
            val androidChannels =
                channels.map { spec ->
                    NotificationChannel(
                        spec.id,
                        categoryChannelName(spec.category),
                        spec.importance,
                    ).apply {
                        group = spec.groupId
                        description = categoryChannelDescription(spec.category)
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                        setShowBadge(spec.showBadge)
                    }
                }
            runCatching {
                notificationManager.createNotificationChannels(androidChannels)
            }
        }
    }

    private fun categoryChannelName(category: Category): String =
        when (category) {
            Category.PRIMARY -> appContext.getString(R.string.channel_new_mail_primary_name)
            Category.TRANSACTIONS -> appContext.getString(R.string.channel_new_mail_transactions_name)
            Category.UPDATES -> appContext.getString(R.string.channel_new_mail_updates_name)
            Category.PROMOTIONS -> appContext.getString(R.string.channel_new_mail_promotions_name)
        }

    private fun categoryChannelDescription(category: Category): String =
        when (category) {
            Category.PRIMARY -> appContext.getString(R.string.channel_new_mail_primary_description)
            Category.TRANSACTIONS -> appContext.getString(R.string.channel_new_mail_transactions_description)
            Category.UPDATES -> appContext.getString(R.string.channel_new_mail_updates_description)
            Category.PROMOTIONS -> appContext.getString(R.string.channel_new_mail_promotions_description)
        }

    fun hasNotificationPermission(): Boolean = isNotificationPermissionGranted(appContext)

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
        val sender =
            firstFrom?.let { addr ->
                addr.name?.takeIf { it.isNotBlank() } ?: addr.email
            } ?: appContext.getString(R.string.unknown_sender)
        val replyAddress = (email.replyTo.firstOrNull() ?: firstFrom)
        val subject =
            email.subject?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.no_subject)
        val preview = email.preview?.takeIf { it.isNotBlank() } ?: ""
        val extractedOtp =
            VerificationCodeExtractor.extract(
                subject = email.subject,
                text = preview,
            )
        val extractedPickup =
            if (extractedOtp == null) {
                PickupCodeExtractor.extract(
                    subject = email.subject,
                    text = preview,
                )
            } else {
                null
            }
        val nowMs = System.currentTimeMillis()
        val extractedSchedule =
            if (extractedOtp == null && extractedPickup == null) {
                ScheduleExtractor.extract(
                    subject = email.subject,
                    text = preview,
                    nowMillis = nowMs,
                )
            } else {
                null
            }

        val promoteOtpLiveUpdate =
            extractedOtp != null &&
                LiveUpdatePolicy.shouldPromoteOtp(
                    settings = settings,
                    otpCode = extractedOtp.code,
                    sdkInt = Build.VERSION.SDK_INT,
                )
        val promotePickupLiveUpdate =
            extractedPickup != null &&
                LiveUpdatePolicy.shouldPromotePickupCode(
                    settings = settings,
                    pickupCode = extractedPickup.code,
                    sdkInt = Build.VERSION.SDK_INT,
                )
        val promoteScheduleLiveUpdate =
            extractedSchedule != null &&
                LiveUpdatePolicy.shouldPromoteSchedule(
                    settings = settings,
                    eventTimeMillis = extractedSchedule.eventTimeMillis,
                    nowMillis = nowMs,
                    sdkInt = Build.VERSION.SDK_INT,
                )
        val isPromoted = promoteOtpLiveUpdate || promotePickupLiveUpdate || promoteScheduleLiveUpdate
        val notificationId =
            when {
                promoteOtpLiveUpdate -> OTP_LIVE_UPDATE_NOTIFICATION_ID
                promotePickupLiveUpdate -> PICKUP_LIVE_UPDATE_NOTIFICATION_ID
                promoteScheduleLiveUpdate -> SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID
                else -> notificationIdForEmail(email.id)
            }

        val openIntent =
            Intent(appContext, MainActivity::class.java).apply {
                action = ACTION_OPEN_THREAD
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_THREAD_ID, email.threadId)
                putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                putExtra(EXTRA_EMAIL_ID, email.id)
            }
        val openPending =
            PendingIntent.getActivity(
                appContext,
                NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_OPEN),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val subjectContainsOtp =
            extractedOtp != null &&
                LiveUpdatePolicy.containsOtpCode(subject, extractedOtp.code)
        val subjectContainsPickup =
            extractedPickup != null &&
                LiveUpdatePolicy.containsOtpCode(subject, extractedPickup.code)
        val contentText =
            when {
                extractedOtp != null && !subjectContainsOtp -> {
                    appContext.getString(R.string.notif_otp_content_text, extractedOtp.code, subject)
                }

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

                else -> {
                    subject
                }
            }
        val bigText =
            buildString {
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
        val alertConfig =
            buildMessageAlertConfig(
                message = message,
                settings = settings,
                silent = silent,
            )
        val channelId =
            resolveMessageChannelId(
                category = message.category,
                account = account,
                promoteOtpLiveUpdate = promoteOtpLiveUpdate,
                promotePickupLiveUpdate = promotePickupLiveUpdate,
                promoteScheduleLiveUpdate = promoteScheduleLiveUpdate,
            )
        val redactShadeContent = settings.appLockEnabled
        val redactLockScreen = settings.notificationPrivacyHideContent || settings.appLockEnabled
        val redactedTitle = NotificationPolicy.redactedTitle(appContext.getString(R.string.app_name))
        val redactedContentText = redactedCountText(count = 1)
        val builder =
            NotificationCompat
                .Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(if (redactShadeContent) redactedTitle else sender)
                .setContentText(if (redactShadeContent) redactedContentText else contentText)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setPriority(
                    if (isPromoted) {
                        NotificationCompat.PRIORITY_HIGH
                    } else if (alertConfig.silent) {
                        NotificationCompat.PRIORITY_LOW
                    } else {
                        NotificationCompat.PRIORITY_DEFAULT
                    },
                ).setNumber(if (isPromoted) 1 else unreadCount)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setSilent(alertConfig.silent)
                .setAutoCancel(true)
                .setContentIntent(openPending)

        if (!redactShadeContent) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }

        when {
            extractedOtp != null && promoteOtpLiveUpdate -> {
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

            extractedPickup != null && promotePickupLiveUpdate -> {
                val shortChip = LiveUpdatePolicy.formatShortCriticalText(extractedPickup.code)
                builder
                    .setOngoing(true)
                    .setRequestPromotedOngoing(true)
                    .setShortCriticalText(shortChip)
                    .setTimeoutAfter(LiveUpdatePolicy.DEFAULT_PICKUP_TIMEOUT_MS)
                    .setShowWhen(true)
                    .setGroupSummary(false)
            }

            extractedSchedule != null && promoteScheduleLiveUpdate -> {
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

            else -> {
                builder
                    .setGroup(groupKey)
                    .setOnlyAlertOnce(alertConfig.onlyAlertOnce)
                    .setGroupAlertBehavior(alertConfig.groupAlertBehavior)
            }
        }

        if (account != null && !redactShadeContent) {
            builder.setSubText(account.email)
        }

        if (redactLockScreen) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedNotification(count = 1, channelId = channelId))
        }

        if (!redactShadeContent) {
            if (extractedOtp != null) {
                val copyOtpIntent =
                    Intent(appContext, NotificationActionReceiver::class.java).apply {
                        action = NotificationActionReceiver.ACTION_COPY_OTP
                        putExtra(EXTRA_EMAIL_ID, email.id)
                        putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                        putExtra(EXTRA_VERIFICATION_CODE, extractedOtp.code)
                    }
                val copyOtpPending =
                    PendingIntent.getBroadcast(
                        appContext,
                        NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_COPY_CODE),
                        copyOtpIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                builder.addAction(
                    0,
                    appContext.getString(R.string.notif_action_copy_otp, extractedOtp.code),
                    copyOtpPending,
                )
            } else if (extractedPickup != null) {
                val copyPickupIntent =
                    Intent(appContext, NotificationActionReceiver::class.java).apply {
                        action = NotificationActionReceiver.ACTION_COPY_OTP
                        putExtra(EXTRA_EMAIL_ID, email.id)
                        putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                        putExtra(EXTRA_VERIFICATION_CODE, extractedPickup.code)
                    }
                val copyPickupPending =
                    PendingIntent.getBroadcast(
                        appContext,
                        NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_COPY_CODE),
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
                val markReadIntent =
                    Intent(appContext, NotificationActionReceiver::class.java).apply {
                        action = NotificationActionReceiver.ACTION_MARK_READ
                        putExtra(EXTRA_EMAIL_ID, email.id)
                        putExtra(EXTRA_THREAD_ID, email.threadId)
                        putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                        putExtra(EXTRA_ACCOUNT_ID, email.accountId)
                        putExtra(EXTRA_SUBJECT, email.subject)
                        putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    }
                val markReadPending =
                    PendingIntent.getBroadcast(
                        appContext,
                        NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_MARK_READ),
                        markReadIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )

                val triageAction = resolveTriageQuickAction(settings)
                val triageIntent =
                    Intent(appContext, NotificationActionReceiver::class.java).apply {
                        action = triageAction.broadcastAction
                        putExtra(EXTRA_EMAIL_ID, email.id)
                        putExtra(EXTRA_THREAD_ID, email.threadId)
                        putExtra(EXTRA_MAILBOX_ID, message.mailboxId)
                        putExtra(EXTRA_ACCOUNT_ID, email.accountId)
                        putExtra(EXTRA_SUBJECT, email.subject)
                        putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    }
                val triagePending =
                    PendingIntent.getBroadcast(
                        appContext,
                        NotificationPolicy.pendingIntentRequestCode(notificationId, triageAction.actionSlot),
                        triageIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )

                if (extractedOtp == null) {
                    val inlineReplyIntent =
                        Intent(appContext, NotificationActionReceiver::class.java).apply {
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
                    val mutableFlag =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            PendingIntent.FLAG_MUTABLE
                        } else {
                            0
                        }
                    val inlineReplyPending =
                        PendingIntent.getBroadcast(
                            appContext,
                            NotificationPolicy.pendingIntentRequestCode(
                                notificationId,
                                NotificationPolicy.ACTION_SLOT_INLINE_REPLY,
                            ),
                            inlineReplyIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
                        )

                    val remoteInput =
                        RemoteInput
                            .Builder(KEY_TEXT_REPLY)
                            .setLabel(appContext.getString(R.string.inline_reply_hint))
                            .build()

                    val replyAction =
                        NotificationCompat.Action
                            .Builder(
                                0,
                                appContext.getString(R.string.action_reply),
                                inlineReplyPending,
                            ).addRemoteInput(remoteInput)
                            .setAllowGeneratedReplies(true)
                            .build()

                    builder.addAction(replyAction)
                }

                builder
                    .addAction(0, appContext.getString(R.string.action_mark_read), markReadPending)
                    .addAction(0, appContext.getString(triageAction.labelResId), triagePending)
            }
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
                val kind =
                    when {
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

    /**
     * Posts an immediate or Live-Update-promoted single message notification routed by [NotificationPolicy].
     */
    fun postRoutedMessageNotification(
        message: NewMessage,
        account: Account?,
        settings: UserSettings,
        silent: Boolean,
        unreadCount: Int = 1,
    ): Boolean {
        if (!settings.notificationsEnabled || !hasNotificationPermission()) return false
        ensureChannels(includeLegacyCategoryChannels = account == null || account.id.isBlank())
        if (account != null) {
            ensureAccountChannels(account)
        }
        val groupKey =
            NotificationPolicy.groupKeyForAccount(
                accountId = message.email.accountId,
                groupByAccount = settings.notificationGroupByAccount,
            )
        return postMessageNotification(
            message = message,
            account = account,
            settings = settings,
            groupKey = groupKey,
            silent = silent,
            unreadCount = unreadCount,
        )
    }

    /**
     * Posts or silently updates in place the single summary notification for a coalesced
     * `(accountId, streamKey)` burst stream, with one-tap downgrade actions to Digest or Silent.
     */
    fun postCoalescedStreamSummaryNotification(
        message: NewMessage,
        account: Account?,
        settings: UserSettings,
        decision: NotificationDecision.CoalesceSummary,
        recentLines: List<String>,
        recentThreadIds: List<String> = listOf(message.email.threadId),
    ) {
        if (!settings.notificationsEnabled || !hasNotificationPermission()) return
        ensureChannels(includeLegacyCategoryChannels = account == null || account.id.isBlank())
        if (account != null) {
            ensureAccountChannels(account)
        }

        val email = message.email
        val sender =
            email.from.firstOrNull()?.let { addr ->
                addr.name?.takeIf { it.isNotBlank() } ?: addr.email
            } ?: appContext.getString(R.string.unknown_sender)
        val latestSubject =
            email.subject?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.no_subject)

        val contentText =
            if (decision.burstCount <= 1) {
                latestSubject
            } else {
                appContext.resources.getQuantityString(
                    R.plurals.notif_burst_summary_text,
                    decision.burstCount,
                    decision.burstCount,
                    latestSubject,
                )
            }

        val inboxStyle =
            NotificationCompat
                .InboxStyle()
                .setBigContentTitle(sender)
                .setSummaryText(
                    account?.email
                        ?: appContext.resources.getQuantityString(
                            R.plurals.notif_summary_new_messages,
                            decision.burstCount,
                            decision.burstCount,
                        ),
                )
        val lines = recentLines.ifEmpty { listOf(latestSubject) }
        for (line in lines.take(6)) {
            inboxStyle.addLine(line)
        }

        val summaryId = decision.summaryNotificationId
        val config =
            buildCoalescedStreamConfig(
                message = message,
                settings = settings,
                decision = decision,
            )
        val threadIds =
            boundedThreadIds(
                buildList {
                    add(email.threadId)
                    addAll(recentThreadIds)
                },
            )
        val windowStart = decision.windowStartedAtMs.toDouble()
        val windowEnd = maxOf(windowStart, email.receivedAt)
        val openIntent =
            buildOpenDigestIntent(
                context = appContext,
                accountId = email.accountId,
                mailboxId = message.mailboxId,
                streamKey = decision.streamKey,
                streamLabel = sender,
                threadIds = threadIds,
                windowStart = windowStart,
                windowEnd = windowEnd,
            )
        val openPending =
            PendingIntent.getActivity(
                appContext,
                config.openRequestCode,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val groupKey =
            NotificationPolicy.groupKeyForAccount(
                accountId = email.accountId,
                groupByAccount = settings.notificationGroupByAccount,
            )

        val burstChannelId = resolveAccountCategoryChannelId(account = account, category = message.category)
        val redactShadeContent = settings.appLockEnabled
        val redactLockScreen = settings.notificationPrivacyHideContent || settings.appLockEnabled
        val redactedTitle = NotificationPolicy.redactedTitle(appContext.getString(R.string.app_name))
        val redactedContentText = redactedCountText(count = decision.burstCount)
        val builder =
            NotificationCompat
                .Builder(appContext, burstChannelId)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(if (redactShadeContent) redactedTitle else sender)
                .setContentText(if (redactShadeContent) redactedContentText else contentText)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setGroup(groupKey)
                .setGroupAlertBehavior(config.groupAlertBehavior)
                .setOnlyAlertOnce(config.onlyAlertOnce)
                .setSilent(config.silent)
                .setNumber(decision.burstCount)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setAutoCancel(true)
                .setContentIntent(openPending)

        if (!redactShadeContent) {
            builder.setStyle(inboxStyle)
        }

        if (account != null && !redactShadeContent) {
            builder.setSubText(account.email)
        }

        if (redactLockScreen) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedNotification(count = decision.burstCount, channelId = burstChannelId))
        }

        if (!redactShadeContent && config.includeQuickActions && decision.streamKey.isNotBlank()) {
            val moveToDigestIntent =
                Intent(appContext, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_STREAM_TO_DIGEST
                    putExtra(EXTRA_ACCOUNT_ID, email.accountId)
                    putExtra(EXTRA_STREAM_KEY, decision.streamKey)
                    putExtra(EXTRA_STREAM_LABEL, sender)
                    putExtra(EXTRA_NOTIFICATION_ID, summaryId)
                }
            val moveToDigestPending =
                PendingIntent.getBroadcast(
                    appContext,
                    config.moveToDigestRequestCode!!,
                    moveToDigestIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val silenceStreamIntent =
                Intent(appContext, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_STREAM_TO_SILENT
                    putExtra(EXTRA_ACCOUNT_ID, email.accountId)
                    putExtra(EXTRA_STREAM_KEY, decision.streamKey)
                    putExtra(EXTRA_STREAM_LABEL, sender)
                    putExtra(EXTRA_NOTIFICATION_ID, summaryId)
                }
            val silenceStreamPending =
                PendingIntent.getBroadcast(
                    appContext,
                    config.silenceStreamRequestCode!!,
                    silenceStreamIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            builder
                .addAction(0, appContext.getString(R.string.notif_action_move_to_digest), moveToDigestPending)
                .addAction(0, appContext.getString(R.string.notif_action_silence_stream), silenceStreamPending)
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, decision.burstCount)
        notificationManager.notify(summaryId, notification)
    }

    /**
     * Posts one quiet grouped digest summary notification per account on [CHANNEL_DIGEST].
     */
    fun postDigestSummaryNotification(
        accountId: String,
        account: Account?,
        items: List<DigestItem>,
        settings: UserSettings,
        currentHour: Int = LocalTime.now().hour,
    ) {
        if (items.isEmpty() || !settings.notificationsEnabled || !hasNotificationPermission()) return
        ensureChannels()

        val accountLabel =
            account?.displayName?.takeIf { it.isNotBlank() }
                ?: account?.email
                ?: appContext.getString(R.string.app_name)
        val title = appContext.getString(R.string.notif_digest_title, accountLabel)
        val summaryText = appContext.resources.getQuantityString(R.plurals.notif_digest_summary_text, items.size, items.size)

        val inboxStyle =
            NotificationCompat
                .InboxStyle()
                .setBigContentTitle(title)
                .setSummaryText(account?.email ?: summaryText)

        for (item in items.take(6)) {
            val sender =
                item.message.email.from.firstOrNull()?.let { addr ->
                    addr.name?.takeIf { it.isNotBlank() } ?: addr.email
                } ?: appContext.getString(R.string.unknown_sender)
            val subject =
                item.message.email.subject
                    ?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.no_subject)
            inboxStyle.addLine("$sender: $subject")
        }

        val digestId = NotificationPolicy.digestNotificationId(accountId)
        val distinctStreamKeys = items.mapNotNull { it.streamKey.takeIf(String::isNotBlank) }.distinct()
        val digestStreamKey = if (distinctStreamKeys.size == 1) distinctStreamKeys.first() else ""
        val digestMailboxId =
            items
                .firstNotNullOfOrNull { item ->
                    item.message.mailboxId.takeIf(String::isNotBlank)
                }.orEmpty()
        val digestThreadIds =
            boundedThreadIds(
                items.map { item -> item.message.email.threadId },
            )
        val windowStart = items.minOfOrNull { it.message.email.receivedAt } ?: 0.0
        val windowEnd = items.maxOfOrNull { it.message.email.receivedAt } ?: windowStart
        val openAppIntent =
            buildOpenDigestIntent(
                context = appContext,
                accountId = accountId,
                mailboxId = digestMailboxId,
                streamKey = digestStreamKey,
                streamLabel = title,
                threadIds = digestThreadIds,
                windowStart = windowStart,
                windowEnd = windowEnd,
            )
        val openAppPending =
            PendingIntent.getActivity(
                appContext,
                digestOpenRequestCode(digestId),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        // Digest channel is IMPORTANCE_LOW and always delivered quietly.
        val redactShadeContent = settings.appLockEnabled
        val redactLockScreen = settings.notificationPrivacyHideContent || settings.appLockEnabled
        val redactedTitle = NotificationPolicy.redactedTitle(appContext.getString(R.string.app_name))
        val redactedContentText = redactedCountText(count = items.size)
        val builder =
            NotificationCompat
                .Builder(appContext, CHANNEL_DIGEST)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(if (redactShadeContent) redactedTitle else title)
                .setContentText(if (redactShadeContent) redactedContentText else summaryText)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                .setSilent(true)
                .setNumber(items.size)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setAutoCancel(true)
                .setContentIntent(openAppPending)

        if (!redactShadeContent) {
            builder.setStyle(inboxStyle)
        }

        if (account != null && !redactShadeContent) {
            builder.setSubText(account.email)
        }

        if (redactLockScreen) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedNotification(count = items.size, channelId = CHANNEL_DIGEST))
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, items.size)
        notificationManager.notify(digestId, notification)
    }

    private fun redactedCountText(count: Int): String =
        if (count <= 1) {
            appContext.getString(R.string.notif_redacted_single)
        } else {
            appContext.resources.getQuantityString(R.plurals.notif_redacted_multiple, count, count)
        }

    /**
     * Posts a high-priority notification for a due snooze or follow-up [reminder] on
     * [CHANNEL_REMINDERS] using [NotificationPolicy.REMINDER_ID_RANGE].
     *
     * Respects [UserSettings.notificationsEnabled], Android `POST_NOTIFICATIONS` permission,
     * and [UserSettings.notificationPrivacyHideContent], and opens the target thread on tap.
     */
    fun postReminderNotification(
        reminder: DueReminder,
        account: Account?,
        settings: UserSettings,
    ): Boolean {
        if (!settings.notificationsEnabled || !hasNotificationPermission()) return false
        ensureChannels(includeLegacyCategoryChannels = account == null || account.id.isBlank())

        val notificationId = notificationIdForReminder(reminder.threadId)
        val sender =
            reminder.sender?.trim()?.takeIf { it.isNotEmpty() }
                ?: appContext.getString(R.string.unknown_sender)
        val subject =
            reminder.subject?.trim()?.takeIf { it.isNotEmpty() }
                ?: appContext.getString(R.string.no_subject)
        val snippet = reminder.snippet?.trim().orEmpty()

        val titleRes = resolveReminderTitleRes(reminder.kind)
        val contentTitle = appContext.getString(titleRes, sender)
        val bigText =
            buildString {
                append(subject)
                if (snippet.isNotEmpty()) {
                    append('\n')
                    append(snippet)
                }
            }

        val openIntent =
            Intent(appContext, MainActivity::class.java).apply {
                action = ACTION_OPEN_THREAD
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_THREAD_ID, reminder.threadId)
                putExtra(EXTRA_MAILBOX_ID, reminder.mailboxId)
                putExtra(EXTRA_EMAIL_ID, reminder.emailId)
                putExtra(EXTRA_ACCOUNT_ID, reminder.accountId)
            }
        val openPending =
            PendingIntent.getActivity(
                appContext,
                NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_OPEN),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(appContext, CHANNEL_REMINDERS)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(contentTitle)
                .setContentText(subject)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setWhen(reminder.remindAt)
                .setShowWhen(true)
                .setNumber(1)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setAutoCancel(true)
                .setContentIntent(openPending)

        if (account != null) {
            builder.setSubText(account.email)
        }

        if (settings.notificationPrivacyHideContent) {
            builder
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicRedactedReminderNotification())
        }

        val notification = builder.build()
        applyLauncherBadgeCount(notification, 1)
        notificationManager.notify(notificationId, notification)
        return true
    }

    private fun buildPublicRedactedReminderNotification(): Notification {
        val appName = appContext.getString(R.string.app_name)
        return NotificationCompat
            .Builder(appContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(NotificationPolicy.redactedTitle(appName))
            .setContentText(appContext.getString(R.string.notif_reminder_redacted_text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()
    }

    private fun buildPublicRedactedNotification(
        count: Int,
        channelId: String = CHANNEL_NEW_MAIL,
    ): Notification {
        val appName = appContext.getString(R.string.app_name)
        val redactedText = redactedCountText(count)
        return NotificationCompat
            .Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_puremail)
            .setContentTitle(NotificationPolicy.redactedTitle(appName))
            .setContentText(redactedText)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .build()
    }

    /**
     * Applies Xiaomi MIUI / HyperOS launcher badge count when `extraNotification.setMessageCount`
     * is available on the platform [Notification] instance. Safe no-op on other OEMs.
     */
    private fun applyLauncherBadgeCount(
        notification: Notification,
        count: Int,
    ) {
        val normalized = count.coerceAtLeast(0)
        runCatching {
            val field = notification.javaClass.getDeclaredField("extraNotification")
            val extraNotification = field.get(notification) ?: return
            val method = extraNotification.javaClass.getDeclaredMethod("setMessageCount", Int::class.javaPrimitiveType)
            method.invoke(extraNotification, normalized)
        }
    }

    fun notifyInlineReplyFailed(
        emailId: String,
        recipient: String,
        subject: String,
        draftSaved: Boolean,
        redactContent: Boolean = false,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val notificationId = notificationIdForEmail("inline_reply_failed:$emailId")
        val openAppIntent =
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val openPending =
            PendingIntent.getActivity(
                appContext,
                NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_OPEN),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val resolvedRecipient = recipient.ifBlank { appContext.getString(R.string.unknown_sender) }
        val bodyText =
            if (redactContent) {
                if (draftSaved) {
                    appContext.getString(R.string.notif_inline_reply_failed_redacted_draft_saved)
                } else {
                    appContext.getString(R.string.notif_inline_reply_failed_redacted_body)
                }
            } else if (draftSaved) {
                appContext.getString(R.string.notif_inline_reply_failed_draft_saved, resolvedRecipient)
            } else {
                appContext.getString(R.string.notif_inline_reply_failed_body, resolvedRecipient)
            }
        val bigText =
            if (subject.isNotBlank()) {
                "$bodyText\n$subject"
            } else {
                bodyText
            }

        val failureConfig = buildInlineReplyFailureNotificationConfig()
        val builder =
            NotificationCompat
                .Builder(appContext, failureConfig.channelId)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(appContext.getString(R.string.notif_inline_reply_failed_title))
                .setContentText(bodyText)
                .setCategory(failureConfig.category)
                .setPriority(failureConfig.priority)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(openPending)

        if (redactContent) {
            builder.setPublicVersion(buildPublicRedactedNotification(count = 1, channelId = failureConfig.channelId))
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }

        notificationManager.notify(notificationId, builder.build())
    }

    fun notifyActionFailed(
        action: String,
        targetId: String,
        targetLabel: String?,
        retryIntent: Intent? = null,
        redactContent: Boolean = false,
    ) {
        if (!hasNotificationPermission()) return
        ensureChannels()

        val notificationId = actionFailureNotificationId(action, targetId)
        val openAppIntent =
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val openPending =
            PendingIntent.getActivity(
                appContext,
                NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_OPEN),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val actionLabel = appContext.getString(actionFailureLabelResId(action))
        val isStreamAction =
            action == NotificationActionReceiver.ACTION_STREAM_TO_DIGEST ||
                action == NotificationActionReceiver.ACTION_STREAM_TO_SILENT
        val resolvedTargetLabel =
            targetLabel?.trim()?.takeIf { it.isNotEmpty() }
                ?: appContext.getString(
                    if (isStreamAction) {
                        R.string.notif_action_failed_stream_fallback
                    } else {
                        R.string.no_subject
                    },
                )
        val title = appContext.getString(R.string.notif_action_failed_title, actionLabel)
        val bodyText =
            if (redactContent) {
                appContext.getString(R.string.notif_action_failed_redacted_body, actionLabel)
            } else if (retryIntent != null) {
                appContext.getString(R.string.notif_action_failed_body, actionLabel, resolvedTargetLabel)
            } else {
                appContext.getString(R.string.notif_action_failed_open_app_body, actionLabel, resolvedTargetLabel)
            }

        val failureConfig = buildInlineReplyFailureNotificationConfig()
        val builder =
            NotificationCompat
                .Builder(appContext, failureConfig.channelId)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(title)
                .setContentText(bodyText)
                .setCategory(failureConfig.category)
                .setPriority(failureConfig.priority)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(openPending)

        if (redactContent) {
            builder.setPublicVersion(buildPublicRedactedNotification(count = 1, channelId = failureConfig.channelId))
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
        }

        if (!redactContent && retryIntent != null) {
            val retryBroadcast =
                Intent(retryIntent).apply {
                    putExtra(EXTRA_FAILURE_NOTIFICATION_ID, notificationId)
                }
            val retryPending =
                PendingIntent.getBroadcast(
                    appContext,
                    NotificationPolicy.pendingIntentRequestCode(notificationId, NotificationPolicy.ACTION_SLOT_MARK_READ),
                    retryBroadcast,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            builder.addAction(0, appContext.getString(R.string.error_action_retry), retryPending)
        }

        notificationManager.notify(notificationId, builder.build())
    }

    fun cancelNotification(notificationId: Int) {
        when (notificationId) {
            OTP_LIVE_UPDATE_NOTIFICATION_ID -> activeOtpEmailId = null
            PICKUP_LIVE_UPDATE_NOTIFICATION_ID -> activePickupEmailId = null
            SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID -> activeScheduleEmailId = null
        }
        notificationManager.cancel(notificationId)
        reconcileGroupSummaries()
    }

    fun cancelEmailNotifications(
        emailIds: Collection<String>,
        streamNotificationIds: Collection<Int> = emptyList(),
    ) {
        val targets =
            resolveCancellationTargets(
                emailIds = emailIds,
                streamNotificationIds = streamNotificationIds,
                activeOtpEmailId = activeOtpEmailId,
                activePickupEmailId = activePickupEmailId,
                activeScheduleEmailId = activeScheduleEmailId,
            )
        if (targets.isEmpty()) return
        for (emailId in emailIds) {
            if (activeOtpEmailId == emailId) activeOtpEmailId = null
            if (activePickupEmailId == emailId) activePickupEmailId = null
            if (activeScheduleEmailId == emailId) activeScheduleEmailId = null
        }
        for (notificationId in targets) {
            notificationManager.cancel(notificationId)
        }
        reconcileGroupSummaries()
    }

    fun cancelStreamNotifications(streamNotificationIds: Collection<Int>) {
        cancelEmailNotifications(
            emailIds = emptyList(),
            streamNotificationIds = streamNotificationIds,
        )
    }

    /**
     * Cancels all active mail, digest, Live Update, reminder, and failure notifications while
     * preserving system foreground service notifications in [NotificationPolicy.SYSTEM_SERVICE_ID_RANGE].
     */
    fun cancelAllMailNotifications() {
        activeOtpEmailId = null
        activePickupEmailId = null
        activeScheduleEmailId = null
        runCatching {
            val fixedIds =
                listOf(
                    OTP_LIVE_UPDATE_NOTIFICATION_ID,
                    REMINDER_LIVE_UPDATE_NOTIFICATION_ID,
                    PICKUP_LIVE_UPDATE_NOTIFICATION_ID,
                    SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID,
                    SEND_FAILURE_NOTIFICATION_ID,
                )
            for (id in fixedIds) {
                notificationManager.cancel(id)
            }
            val active = notificationManager.activeNotifications ?: return
            for (sbn in active) {
                if (isMailContentNotification(sbn.id, sbn.notification?.group)) {
                    notificationManager.cancel(sbn.tag, sbn.id)
                }
            }
        }
    }

    fun notifySendFailure(
        subject: String?,
        recipient: String?,
        errorMessage: String?,
        failedCount: Int = 1,
        redactContent: Boolean = false,
    ) {
        if (!hasNotificationPermission()) {
            Log.w(TAG, "Skipping send failure notification: permission not granted")
            return
        }
        ensureChannels()

        val title =
            if (failedCount > 1) {
                appContext.resources.getQuantityString(R.plurals.notification_send_failed_title_multiple, failedCount, failedCount)
            } else {
                appContext.getString(R.string.notification_send_failed_title)
            }
        val subjectText =
            subject?.trim()?.takeIf { it.isNotEmpty() }
                ?: appContext.getString(R.string.outbox_no_subject)
        val detail =
            buildString {
                if (!recipient.isNullOrBlank()) {
                    append(recipient.trim())
                    append(" · ")
                }
                append(subjectText)
                if (!errorMessage.isNullOrBlank()) {
                    append("\n")
                    append(errorMessage.trim())
                }
            }

        val intent =
            Intent(appContext, MainActivity::class.java).apply {
                action = ACTION_OPEN_OUTBOX
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        val pendingIntent =
            PendingIntent.getActivity(
                appContext,
                SEND_FAILURE_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val contentText =
            if (redactContent) {
                appContext.getString(R.string.notification_send_failed_redacted_body)
            } else if (!recipient.isNullOrBlank()) {
                "${recipient.trim()} · $subjectText"
            } else {
                subjectText
            }
        val builder =
            NotificationCompat
                .Builder(appContext, CHANNEL_SEND_FAILURES)
                .setSmallIcon(R.drawable.ic_stat_puremail)
                .setContentTitle(title)
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)

        if (redactContent) {
            builder.setPublicVersion(
                buildPublicRedactedNotification(
                    count = failedCount.coerceAtLeast(1),
                    channelId = CHANNEL_SEND_FAILURES,
                ),
            )
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(detail))
        }

        val notification = builder.build()

        runCatching {
            notificationManager.notify(SEND_FAILURE_NOTIFICATION_ID, notification)
        }.onFailure { err ->
            Log.w(TAG, "Failed to post send failure notification", err)
        }
    }

    fun cancelSendFailureNotification() {
        runCatching {
            notificationManager.cancel(SEND_FAILURE_NOTIFICATION_ID)
        }
    }

    fun reconcileGroupSummaries() {
        runCatching {
            val active = notificationManager.activeNotifications ?: return
            val summaries = mutableListOf<android.service.notification.StatusBarNotification>()
            val childCountsByGroup = mutableMapOf<String, Int>()
            for (sbn in active) {
                val notification = sbn.notification ?: continue
                val group = notification.group ?: continue
                if (!NotificationPolicy.isMailNotificationGroup(group)) continue
                val isSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
                if (isSummary) {
                    summaries.add(sbn)
                } else {
                    childCountsByGroup[group] = (childCountsByGroup[group] ?: 0) + 1
                }
            }
            for (summary in summaries) {
                val group = summary.notification?.group ?: continue
                if ((childCountsByGroup[group] ?: 0) == 0) {
                    notificationManager.cancel(summary.tag, summary.id)
                }
            }
        }
    }

    companion object {
        private const val TAG = "NotificationHelper"
        const val CHANNEL_NEW_MAIL = "new-mail"
        const val CHANNEL_NEW_MAIL_PRIMARY = "new-mail-primary"
        const val CHANNEL_NEW_MAIL_TRANSACTIONS = "new-mail-transactions"
        const val CHANNEL_NEW_MAIL_UPDATES = "new-mail-updates"
        const val CHANNEL_NEW_MAIL_PROMOTIONS = "new-mail-promotions"
        val LEGACY_CATEGORY_CHANNEL_IDS: Set<String> =
            setOf(
                CHANNEL_NEW_MAIL_PRIMARY,
                CHANNEL_NEW_MAIL_TRANSACTIONS,
                CHANNEL_NEW_MAIL_UPDATES,
                CHANNEL_NEW_MAIL_PROMOTIONS,
            )
        const val CHANNEL_PUSH_SERVICE = "push-service"
        const val ACCOUNT_CHANNEL_GROUP_PREFIX = "account-group:"
        const val ACCOUNT_CHANNEL_PREFIX = "account:"

        fun channelIdForCategory(category: Category): String =
            when (category) {
                Category.PRIMARY -> CHANNEL_NEW_MAIL_PRIMARY
                Category.TRANSACTIONS -> CHANNEL_NEW_MAIL_TRANSACTIONS
                Category.UPDATES -> CHANNEL_NEW_MAIL_UPDATES
                Category.PROMOTIONS -> CHANNEL_NEW_MAIL_PROMOTIONS
            }

        fun accountChannelGroupId(accountId: String): String = "$ACCOUNT_CHANNEL_GROUP_PREFIX$accountId"

        fun channelIdForAccountCategory(
            accountId: String,
            category: Category,
        ): String {
            val suffix =
                when (category) {
                    Category.PRIMARY -> "primary"
                    Category.TRANSACTIONS -> "transactions"
                    Category.UPDATES -> "updates"
                    Category.PROMOTIONS -> "promotions"
                }
            return "$ACCOUNT_CHANNEL_PREFIX$accountId:$suffix"
        }

        fun accountGroupLabel(account: Account): String =
            account.displayName
                .trim()
                .ifBlank { account.email.trim() }
                .ifBlank { account.id }

        fun resolveAccountCategoryChannelId(
            account: Account?,
            category: Category,
        ): String =
            if (account != null && account.id.isNotBlank()) {
                channelIdForAccountCategory(account.id, category)
            } else {
                channelIdForCategory(category)
            }

        internal fun resolveMessageChannelId(
            category: Category,
            account: Account?,
            promoteOtpLiveUpdate: Boolean = false,
            promotePickupLiveUpdate: Boolean = false,
            promoteScheduleLiveUpdate: Boolean = false,
        ): String =
            when {
                promoteOtpLiveUpdate -> CHANNEL_OTP_LIVE_UPDATES
                promotePickupLiveUpdate -> CHANNEL_PICKUP_LIVE_UPDATES
                promoteScheduleLiveUpdate -> CHANNEL_SCHEDULE_LIVE_UPDATES
                else -> resolveAccountCategoryChannelId(account = account, category = category)
            }

        private fun defaultImportanceForCategory(category: Category): Int =
            when (category) {
                Category.PRIMARY -> NotificationManager.IMPORTANCE_HIGH
                Category.TRANSACTIONS -> NotificationManager.IMPORTANCE_DEFAULT
                Category.UPDATES -> NotificationManager.IMPORTANCE_LOW
                Category.PROMOTIONS -> NotificationManager.IMPORTANCE_LOW
            }

        private fun defaultShowBadgeForCategory(category: Category): Boolean =
            when (category) {
                Category.PRIMARY -> true
                Category.TRANSACTIONS -> true
                Category.UPDATES -> true
                Category.PROMOTIONS -> false
            }

        internal data class AccountChannelGroupSpec(
            val id: String,
            val name: String,
        )

        internal data class AccountChannelSpec(
            val id: String,
            val groupId: String,
            val category: Category,
            val importance: Int,
            val showBadge: Boolean,
        )

        internal data class AccountChannelSyncPlan(
            val groupsToUpsert: List<AccountChannelGroupSpec>,
            val channelsToUpsert: List<AccountChannelSpec>,
            val channelIdsToDelete: List<String>,
            val groupIdsToDelete: List<String>,
        )

        internal fun computeAccountChannelSyncPlan(
            accounts: Collection<Account>,
            existingGroupIds: Set<String> = emptySet(),
            existingChannelIds: Set<String> = emptySet(),
        ): AccountChannelSyncPlan {
            val groupsToUpsert = mutableListOf<AccountChannelGroupSpec>()
            val channelsToUpsert = mutableListOf<AccountChannelSpec>()
            val expectedGroupIds = HashSet<String>()
            val expectedChannelIds = HashSet<String>()

            for (account in accounts) {
                if (account.id.isBlank()) continue
                val groupId = accountChannelGroupId(account.id)
                if (!expectedGroupIds.add(groupId)) continue
                groupsToUpsert.add(
                    AccountChannelGroupSpec(
                        id = groupId,
                        name = accountGroupLabel(account),
                    ),
                )
                for (category in Category.entries) {
                    val channelId = channelIdForAccountCategory(account.id, category)
                    expectedChannelIds.add(channelId)
                    channelsToUpsert.add(
                        AccountChannelSpec(
                            id = channelId,
                            groupId = groupId,
                            category = category,
                            importance = defaultImportanceForCategory(category),
                            showBadge = defaultShowBadgeForCategory(category),
                        ),
                    )
                }
            }

            val hasConnectedAccounts = expectedGroupIds.isNotEmpty()
            val channelIdsToDelete =
                existingChannelIds
                    .filter { channelId ->
                        (channelId.startsWith(ACCOUNT_CHANNEL_PREFIX) && channelId !in expectedChannelIds) ||
                            (hasConnectedAccounts && channelId in LEGACY_CATEGORY_CHANNEL_IDS)
                    }.sorted()
            val groupIdsToDelete =
                existingGroupIds
                    .filter { it.startsWith(ACCOUNT_CHANNEL_GROUP_PREFIX) && it !in expectedGroupIds }
                    .sorted()

            return AccountChannelSyncPlan(
                groupsToUpsert = groupsToUpsert,
                channelsToUpsert = channelsToUpsert,
                channelIdsToDelete = channelIdsToDelete,
                groupIdsToDelete = groupIdsToDelete,
            )
        }

        const val CHANNEL_OTP_LIVE_UPDATES = "otp-live-updates"
        const val CHANNEL_PICKUP_LIVE_UPDATES = "pickup-live-updates"
        const val CHANNEL_SCHEDULE_LIVE_UPDATES = "schedule-live-updates"
        const val CHANNEL_DIGEST = "digest"
        const val CHANNEL_SEND_FAILURES = "send-failures"
        const val CHANNEL_REMINDERS = "reminders"

        const val GROUP_NEW_MAIL = "top.xihale.puremail.NEW_MAIL"
        const val OTP_LIVE_UPDATE_NOTIFICATION_ID = 4000
        const val REMINDER_LIVE_UPDATE_NOTIFICATION_ID = 4001
        const val PICKUP_LIVE_UPDATE_NOTIFICATION_ID = 4002
        const val SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID = 4003
        const val PROGRESS_LIVE_UPDATE_NOTIFICATION_ID = 4004
        const val SEND_FAILURE_NOTIFICATION_ID = 4005

        @Volatile
        private var activeOtpEmailId: String? = null

        @Volatile
        private var activePickupEmailId: String? = null

        @Volatile
        private var activeScheduleEmailId: String? = null

        const val KEY_TEXT_REPLY = "key_text_reply"

        const val ACTION_OPEN_THREAD = "top.xihale.puremail.ACTION_OPEN_THREAD"
        const val ACTION_REPLY_EMAIL = "top.xihale.puremail.ACTION_REPLY_EMAIL"
        const val ACTION_OPEN_OUTBOX = "top.xihale.puremail.ACTION_OPEN_OUTBOX"
        const val ACTION_OPEN_DIGEST = "top.xihale.puremail.ACTION_OPEN_DIGEST"

        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_THREAD_IDS = "extra_thread_ids"
        const val EXTRA_MAILBOX_ID = "extra_mailbox_id"
        const val EXTRA_EMAIL_ID = "extra_email_id"
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
        const val EXTRA_SENDER_EMAIL = "extra_sender_email"
        const val EXTRA_SENDER_NAME = "extra_sender_name"
        const val EXTRA_SUBJECT = "extra_subject"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_FAILURE_NOTIFICATION_ID = "extra_failure_notification_id"
        const val EXTRA_VERIFICATION_CODE = "extra_verification_code"
        const val EXTRA_STREAM_KEY = "extra_stream_key"
        const val EXTRA_STREAM_LABEL = "extra_stream_label"
        const val EXTRA_WINDOW_START = "extra_window_start"
        const val EXTRA_WINDOW_END = "extra_window_end"

        const val MAX_DIGEST_INTENT_THREAD_IDS = 50

        fun boundedThreadIds(
            threadIds: Iterable<String>,
            maxCount: Int = MAX_DIGEST_INTENT_THREAD_IDS,
        ): ArrayList<String> {
            val result = ArrayList<String>()
            val seen = LinkedHashSet<String>()
            for (rawId in threadIds) {
                val id = rawId.trim()
                if (id.isNotEmpty() && seen.add(id)) {
                    result.add(id)
                    if (result.size >= maxCount) break
                }
            }
            return result
        }

        fun buildOpenDigestIntent(
            context: Context,
            accountId: String,
            mailboxId: String,
            streamKey: String,
            streamLabel: String,
            threadIds: List<String>,
            windowStart: Double = 0.0,
            windowEnd: Double = windowStart,
        ): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_DIGEST
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_ACCOUNT_ID, accountId)
                putExtra(EXTRA_MAILBOX_ID, mailboxId)
                putExtra(EXTRA_STREAM_KEY, streamKey)
                putExtra(EXTRA_STREAM_LABEL, streamLabel)
                putStringArrayListExtra(EXTRA_THREAD_IDS, boundedThreadIds(threadIds))
                putExtra(EXTRA_WINDOW_START, windowStart)
                putExtra(EXTRA_WINDOW_END, windowEnd)
            }

        fun notificationIdForEmail(emailId: String): Int = NotificationPolicy.notificationIdForEmail(emailId)

        fun notificationIdForReminder(threadId: String): Int = NotificationPolicy.notificationIdForReminder(threadId)

        @StringRes
        internal fun resolveReminderTitleRes(kind: ReminderKind): Int =
            when (kind) {
                ReminderKind.SNOOZE -> R.string.notif_reminder_snooze_title
                ReminderKind.FOLLOW_UP -> R.string.notif_reminder_follow_up_title
            }

        internal data class TriageQuickActionConfig(
            val broadcastAction: String,
            val actionSlot: Int,
            @StringRes val labelResId: Int,
        )

        internal fun resolveTriageQuickAction(settings: UserSettings): TriageQuickActionConfig =
            when (settings.notificationPrimaryAction) {
                NotificationTriageAction.DELETE -> {
                    TriageQuickActionConfig(
                        broadcastAction = NotificationActionReceiver.ACTION_DELETE,
                        actionSlot = NotificationPolicy.ACTION_SLOT_DELETE,
                        labelResId = R.string.action_delete,
                    )
                }

                NotificationTriageAction.ARCHIVE -> {
                    TriageQuickActionConfig(
                        broadcastAction = NotificationActionReceiver.ACTION_ARCHIVE,
                        actionSlot = NotificationPolicy.ACTION_SLOT_ARCHIVE,
                        labelResId = R.string.action_archive,
                    )
                }
            }

        internal data class InlineReplyFailureNotificationConfig(
            val channelId: String,
            val priority: Int,
            val category: String,
        )

        internal fun buildInlineReplyFailureNotificationConfig(): InlineReplyFailureNotificationConfig =
            InlineReplyFailureNotificationConfig(
                channelId = CHANNEL_SEND_FAILURES,
                priority = NotificationCompat.PRIORITY_HIGH,
                category = NotificationCompat.CATEGORY_ERROR,
            )

        internal fun actionFailureNotificationId(
            action: String,
            targetId: String,
        ): Int = notificationIdForEmail("action_failed:$action:$targetId")

        @StringRes
        internal fun actionFailureLabelResId(action: String): Int =
            when (action) {
                NotificationActionReceiver.ACTION_MARK_READ -> R.string.action_mark_read
                NotificationActionReceiver.ACTION_ARCHIVE -> R.string.action_archive
                NotificationActionReceiver.ACTION_DELETE -> R.string.action_delete
                NotificationActionReceiver.ACTION_STREAM_TO_DIGEST -> R.string.notif_action_move_to_digest
                NotificationActionReceiver.ACTION_STREAM_TO_SILENT -> R.string.notif_action_silence_stream
                else -> R.string.notif_action_failed_generic_action
            }

        internal fun buildEmailActionRetryIntent(
            context: Context,
            action: String,
            emailId: String,
            mailboxId: String?,
            threadId: String?,
            accountId: String?,
            subject: String?,
            notificationId: Int,
        ): Intent =
            Intent(context, NotificationActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_EMAIL_ID, emailId)
                if (!mailboxId.isNullOrBlank()) putExtra(EXTRA_MAILBOX_ID, mailboxId)
                if (!threadId.isNullOrBlank()) putExtra(EXTRA_THREAD_ID, threadId)
                if (!accountId.isNullOrBlank()) putExtra(EXTRA_ACCOUNT_ID, accountId)
                if (!subject.isNullOrBlank()) putExtra(EXTRA_SUBJECT, subject)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }

        internal fun buildStreamActionRetryIntent(
            context: Context,
            action: String,
            accountId: String,
            streamKey: String,
            streamLabel: String?,
            notificationId: Int,
        ): Intent =
            Intent(context, NotificationActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_ACCOUNT_ID, accountId)
                putExtra(EXTRA_STREAM_KEY, streamKey)
                if (!streamLabel.isNullOrBlank()) putExtra(EXTRA_STREAM_LABEL, streamLabel)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }

        internal data class MessageAlertConfig(
            val groupAlertBehavior: Int,
            val onlyAlertOnce: Boolean,
            val silent: Boolean,
        )

        internal data class CoalescedStreamConfig(
            val groupAlertBehavior: Int,
            val onlyAlertOnce: Boolean,
            val silent: Boolean,
            val openRequestCode: Int,
            val moveToDigestRequestCode: Int?,
            val silenceStreamRequestCode: Int?,
            val includeQuickActions: Boolean,
        )

        internal fun buildMessageAlertConfig(
            message: NewMessage,
            settings: UserSettings,
            silent: Boolean,
        ): MessageAlertConfig {
            val categorySilent = message.category in settings.silentNotificationCategories
            return MessageAlertConfig(
                groupAlertBehavior = NotificationCompat.GROUP_ALERT_CHILDREN,
                onlyAlertOnce = true,
                silent = silent || categorySilent,
            )
        }

        internal fun digestOpenRequestCode(digestId: Int): Int =
            NotificationPolicy.pendingIntentRequestCode(
                digestId,
                NotificationPolicy.ACTION_SLOT_OPEN,
            )

        internal fun buildCoalescedStreamConfig(
            message: NewMessage,
            settings: UserSettings,
            decision: NotificationDecision.CoalesceSummary,
        ): CoalescedStreamConfig {
            val summaryId = decision.summaryNotificationId
            val effectiveSilent =
                decision.silent || !decision.isInitialAlert ||
                    message.category in settings.silentNotificationCategories
            val showQuickActions = settings.notificationShowQuickActions && !settings.appLockEnabled
            return CoalescedStreamConfig(
                groupAlertBehavior = NotificationCompat.GROUP_ALERT_CHILDREN,
                onlyAlertOnce = !decision.isInitialAlert,
                silent = effectiveSilent,
                openRequestCode =
                    NotificationPolicy.pendingIntentRequestCode(
                        summaryId,
                        NotificationPolicy.ACTION_SLOT_OPEN,
                    ),
                moveToDigestRequestCode =
                    if (showQuickActions) {
                        NotificationPolicy.pendingIntentRequestCode(
                            summaryId,
                            NotificationPolicy.ACTION_SLOT_STREAM_TO_DIGEST,
                        )
                    } else {
                        null
                    },
                silenceStreamRequestCode =
                    if (showQuickActions) {
                        NotificationPolicy.pendingIntentRequestCode(
                            summaryId,
                            NotificationPolicy.ACTION_SLOT_STREAM_TO_SILENT,
                        )
                    } else {
                        null
                    },
                includeQuickActions = showQuickActions,
            )
        }

        internal fun isMailContentNotification(
            notificationId: Int,
            groupKey: String?,
        ): Boolean {
            if (notificationId in NotificationPolicy.SYSTEM_SERVICE_ID_RANGE) return false
            return notificationId in NotificationPolicy.EMAIL_ID_RANGE ||
                notificationId in NotificationPolicy.STREAM_DIGEST_ID_RANGE ||
                notificationId in NotificationPolicy.REMINDER_ID_RANGE ||
                notificationId in NotificationPolicy.LIVE_UPDATE_ID_RANGE ||
                NotificationPolicy.isMailNotificationGroup(groupKey)
        }

        internal fun resolveCancellationTargets(
            emailIds: Collection<String>,
            streamNotificationIds: Collection<Int>,
            activeOtpEmailId: String? = null,
            activePickupEmailId: String? = null,
            activeScheduleEmailId: String? = null,
        ): List<Int> {
            if (emailIds.isEmpty() && streamNotificationIds.isEmpty()) return emptyList()
            val targets = LinkedHashSet<Int>()
            for (emailId in emailIds) {
                targets.add(notificationIdForEmail(emailId))
                if (activeOtpEmailId == emailId) targets.add(OTP_LIVE_UPDATE_NOTIFICATION_ID)
                if (activePickupEmailId == emailId) targets.add(PICKUP_LIVE_UPDATE_NOTIFICATION_ID)
                if (activeScheduleEmailId == emailId) targets.add(SCHEDULE_LIVE_UPDATE_NOTIFICATION_ID)
            }
            for (summaryId in streamNotificationIds) {
                if (summaryId in NotificationPolicy.STREAM_DIGEST_ID_RANGE) {
                    targets.add(summaryId)
                }
            }
            return targets.toList()
        }
    }
}
