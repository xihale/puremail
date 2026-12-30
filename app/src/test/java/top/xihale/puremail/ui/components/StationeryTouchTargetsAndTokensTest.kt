package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadAttachmentPreview
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.core.Unsubscribe
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.accounts.SecuritySelectorRow
import top.xihale.puremail.feature.compose.ComposeAttachmentChip
import top.xihale.puremail.feature.compose.ComposeFollowUpChip
import top.xihale.puremail.feature.compose.ComposeInlineErrorBanner
import top.xihale.puremail.feature.compose.ComposeLocalDraftRecoveryBanner
import top.xihale.puremail.feature.compose.ComposeQuotedTextCard
import top.xihale.puremail.feature.compose.ComposeTopBarActions
import top.xihale.puremail.feature.compose.ContactsPermissionBanner
import top.xihale.puremail.feature.compose.RecipientChipRow
import top.xihale.puremail.feature.inbox.ThreadRow
import top.xihale.puremail.feature.mailboxes.AggregateSyncState
import top.xihale.puremail.feature.mailboxes.SyncStatusPill
import top.xihale.puremail.feature.onboarding.BackgroundOptionCard
import top.xihale.puremail.feature.onboarding.OnboardingScreen
import top.xihale.puremail.feature.outbox.OutboxMessageCard
import top.xihale.puremail.feature.settings.ActionToggleRow
import top.xihale.puremail.feature.settings.CustomFolderSyncRow
import top.xihale.puremail.feature.settings.EditorSectionCard
import top.xihale.puremail.feature.settings.InboxRuleCard
import top.xihale.puremail.feature.settings.PerAccountNotificationCard
import top.xihale.puremail.feature.settings.SignatureFormatButton
import top.xihale.puremail.feature.settings.SignaturePlacementSegmentedControl
import top.xihale.puremail.feature.thread.MessageCard
import top.xihale.puremail.feature.thread.NotSpamUnblockDialog
import top.xihale.puremail.feature.thread.SpamWarningBanner
import top.xihale.puremail.feature.thread.ThreadSubjectHeader
import top.xihale.puremail.theme.PureMailTheme
import top.xihale.puremail.ui.icons.CloudSync
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.FormatBold
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.ui.icons.Sync

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class StationeryTouchTargetsAndTokensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    @Composable
    private fun WithFontScale(
        fontScale: Float,
        themePreference: ThemePreference = ThemePreference.LIGHT,
        pureDark: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val currentDensity = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density = currentDensity.density, fontScale = fontScale),
        ) {
            PureMailTheme(
                themePreference = themePreference,
                pureDark = pureDark,
                reduceMotion = true,
                content = content,
            )
        }
    }

    @Test
    fun composeTopBarActions_separate48dpScheduleSendAndSendWithSafeGap() {
        var scheduleClicks = 0
        var sendClicks = 0

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                ComposeTopBarActions(
                    discardEnabled = true,
                    sendControlsEnabled = true,
                    isSending = false,
                    onDiscard = {},
                    onScheduleSend = { scheduleClicks++ },
                    onSend = { sendClicks++ },
                )
            }
        }

        val moreOptionsNode = composeRule.onNodeWithContentDescription(resString(R.string.compose_more_options))
        val sendNode = composeRule.onNodeWithText(resString(R.string.compose_send))

        moreOptionsNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        sendNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val moreOptionsBounds = moreOptionsNode.getUnclippedBoundsInRoot()
        val sendBounds = sendNode.getUnclippedBoundsInRoot()
        val horizontalGap = sendBounds.left - moreOptionsBounds.right
        assertTrue(
            "Expected >= 8.dp gap between More options and Send, got $horizontalGap",
            horizontalGap >= 8.dp,
        )

        moreOptionsNode.performClick()
        composeRule
            .onNodeWithText(resString(R.string.compose_schedule_send_options))
            .performClick()
        sendNode.performClick()
        assertTrue(scheduleClicks == 1 && sendClicks == 1)
    }

    @Test
    fun composeRecipientControlsAndContactsBanner_meet48dpAtLargeFontScale() {
        composeRule.setContent {
            WithFontScale(fontScale = 1.3f) {
                Column(modifier = Modifier.width(360.dp)) {
                    RecipientChipRow(
                        label = resString(R.string.compose_field_to),
                        recipients = listOf(Address("Maya", "maya@studio.co")),
                        input = "",
                        onInputChange = {},
                        onCommit = {},
                        onRemove = {},
                        onPickContact = {},
                        trailingAction = {
                            StationeryCompactTonalIconButton(
                                onClick = {},
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = resString(R.string.compose_show_cc_bcc),
                            )
                        },
                    )
                    ContactsPermissionBanner(
                        permanentlyDenied = false,
                        onAllow = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_pick_contact))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_show_cc_bcc))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.compose_contacts_banner_allow))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription(resString(R.string.compose_contacts_banner_dismiss))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun outboxMessageCard_wraps48dpPillsCleanlyAt360dpAndLargeFontScale() {
        val scheduledMessage =
            OutboxMessage(
                id = "op-1",
                accountId = "acc-1",
                recipients = listOf("maya@studio.co"),
                subject = "Q4 design review notes",
                createdAt = 1_765_850_000_000L,
                scheduledAt = 1_765_900_000_000L,
                status = OutboxStatus.SCHEDULED,
            )
        val failedMessage =
            OutboxMessage(
                id = "op-2",
                accountId = "acc-1",
                recipients = listOf("alex@puremail.app"),
                subject = "Follow-up summary",
                createdAt = 1_765_850_000_000L,
                status = OutboxStatus.FAILED,
                lastError = "network: timeout",
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.3f) {
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    OutboxMessageCard(
                        message = scheduledMessage,
                        accountEmail = "alex@puremail.app",
                        formattedTime = "Tomorrow 09:00",
                        isBusy = false,
                        onRetry = {},
                        onReschedule = {},
                        onEdit = {},
                        onCancel = {},
                    )
                    OutboxMessageCard(
                        message = failedMessage,
                        accountEmail = "alex@puremail.app",
                        formattedTime = "10:00",
                        isBusy = false,
                        onRetry = {},
                        onReschedule = {},
                        onEdit = {},
                        onCancel = {},
                    )
                }
            }
        }

        val rescheduleNode = composeRule.onNodeWithText(resString(R.string.outbox_action_reschedule))
        val retryNode = composeRule.onNodeWithText(resString(R.string.outbox_action_retry))
        rescheduleNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        retryNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        assertTrue(
            "Reschedule pill should not overflow 360.dp viewport",
            rescheduleNode.getUnclippedBoundsInRoot().right <= 360.dp,
        )
        assertTrue(
            "Retry pill should not overflow 360.dp viewport",
            retryNode.getUnclippedBoundsInRoot().right <= 360.dp,
        )
    }

    @Test
    fun threadReaderHeaderAndSpamBanner_meet48dpTargetsAtLargeFontScale() {
        composeRule.setContent {
            WithFontScale(fontScale = 1.3f) {
                Column(modifier = Modifier.width(360.dp)) {
                    ThreadSubjectHeader(
                        subject = "Quarterly design review",
                        isFlagged = false,
                        remindAt = 1_765_900_000_000.0,
                        timeFormat = TimeFormatPreference.H24,
                        onToggleFlag = {},
                        onOpenRemind = {},
                        onClearRemind = {},
                    )
                    SpamWarningBanner(
                        onNotSpam = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.thread_cd_flag_conversation))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.snoozed_unsnooze))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.spam_action_not_spam))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun inboxThreadRowStarAndDrawerSyncControls_meet48dpTouchTargets() {
        val email =
            EmailSummary(
                id = "e-1",
                accountId = "acc-1",
                threadId = "t-1",
                subject = "Design tokens",
                from = listOf(Address("Maya", "maya@studio.co")),
                preview = "Checking 48dp touch targets across all screens.",
                receivedAt = 1_765_850_000_000.0,
            )
        val thread =
            ThreadSummary(
                key = "k-1",
                threadId = "t-1",
                mailboxId = "INBOX",
                accountId = "acc-1",
                latest = email,
                messageCount = 1,
                unreadCount = 1,
                isFlagged = false,
                hasAttachment = false,
                lastReceivedAt = email.receivedAt,
                category = Category.PRIMARY,
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                Column(modifier = Modifier.width(360.dp)) {
                    ThreadRow(
                        thread = thread,
                        isSelected = false,
                        isSelectionMode = false,
                        accountDotColor = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        swipeLeftAction = SwipeAction.ARCHIVE,
                        swipeRightAction = SwipeAction.MARK_READ,
                        hapticsEnabled = false,
                        onClick = {},
                        onLongClick = {},
                        onToggleFlag = {},
                        onSwipeAction = {},
                    )
                    StationeryIconButton(
                        onClick = {},
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = resString(R.string.drawer_cd_sync_all),
                    )
                    SyncStatusPill(
                        state = AggregateSyncState.FAILED,
                        onClick = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithContentDescription(resString(R.string.inbox_cd_flag))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription(resString(R.string.drawer_cd_sync_all))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.drawer_sync_error))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun sharedStationeryPrimitivesAndSettingsCards_renderInLightDarkAndPureDark() {
        val sampleAccount =
            Account(
                id = "acc-1",
                email = "alex@puremail.app",
                displayName = "Alex",
                username = "alex@puremail.app",
                imap = ServerEndpoint("imap.puremail.app", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.puremail.app", 465, Security.TLS),
                color = 0xFF2D7FF9,
                authentication = Authentication.PASSWORD,
            )

        val themes =
            listOf(
                ThemePreference.LIGHT to false,
                ThemePreference.DARK to false,
                ThemePreference.DARK to true,
            )

        composeRule.setContent {
            Column(
                modifier =
                    Modifier
                        .width(360.dp)
                        .verticalScroll(rememberScrollState()),
            ) {
                themes.forEachIndexed { idx, (pref, pureDark) ->
                    WithFontScale(fontScale = 1.0f, themePreference = pref, pureDark = pureDark) {
                        Column {
                            StationeryPrimaryButton(onClick = {}) {
                                Text("Save $idx")
                            }
                            StationeryPillButton(onClick = {}) {
                                Text("Action $idx")
                            }
                            StationeryCompactTonalIconButton(
                                onClick = {},
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = "Schedule $idx",
                            )
                            StationeryTextField(
                                value = "",
                                onValueChange = {},
                                placeholder = { Text("Search $idx") },
                                singleLine = true,
                            )
                            if (idx == 0) {
                                PerAccountNotificationCard(
                                    account = sampleAccount,
                                    isSilenced = false,
                                    notificationsEnabled = true,
                                    onToggleMuted = {},
                                    onOpenAccountChannels = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        themes.indices.forEach { idx ->
            composeRule.onNodeWithText("Save $idx").assertHeightIsAtLeast(52.dp)
            composeRule.onNodeWithText("Action $idx").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            composeRule
                .onNodeWithContentDescription("Schedule $idx")
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithContentDescription(resString(R.string.settings_notifications_account_channels_cd))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun notSpamUnblockDialog_usesStationeryDialogAndInvokesCallbacks() {
        var unblockClicks = 0
        var moveOnlyClicks = 0

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = ThemePreference.DARK, pureDark = true) {
                Box {
                    NotSpamUnblockDialog(
                        senderEmail = "alerts@example.com",
                        onDismissRequest = {},
                        onMoveAndUnblock = { unblockClicks++ },
                        onMoveOnly = { moveOnlyClicks++ },
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.spam_not_spam_move_and_unblock))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(resString(R.string.spam_not_spam_move_only))
            .assertIsDisplayed()
            .performClick()
        assertTrue(unblockClicks == 1 && moveOnlyClicks == 1)
    }

    @Test
    fun stationeryIconButton_meets48dpMinimumTouchTarget() {
        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                StationeryIconButton(
                    onClick = {},
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close",
                )
            }
        }

        composeRule
            .onNodeWithContentDescription("Close")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun composeBannersAndQuotedTextDismissButtons_meet48dpInLightTheme() {
        assertComposeBannersAndQuotedTextTouchTargets(ThemePreference.LIGHT)
    }

    @Test
    fun composeBannersAndQuotedTextDismissButtons_meet48dpInDarkTheme() {
        assertComposeBannersAndQuotedTextTouchTargets(ThemePreference.DARK)
    }

    private fun assertComposeBannersAndQuotedTextTouchTargets(themePreference: ThemePreference) {
        var recoveryDismissClicks = 0
        var errorDismissClicks = 0
        var removeQuotedClicks = 0

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = themePreference) {
                val quotedState = rememberTextFieldState("On Mon, Maya wrote:\n> See attached notes.")
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    ComposeLocalDraftRecoveryBanner(
                        draftSubject = "Q4 Planning",
                        draftBody = "Draft body",
                        onResume = {},
                        onDiscard = {},
                        onDismiss = { recoveryDismissClicks++ },
                    )
                    ComposeInlineErrorBanner(
                        errorText = "Unable to save draft",
                        onDismiss = { errorDismissClicks++ },
                    )
                    ComposeQuotedTextCard(
                        quotedFieldState = quotedState,
                        showQuoted = true,
                        onToggleShowQuoted = {},
                        onRemoveQuoted = { removeQuotedClicks++ },
                    )
                }
            }
        }

        val recoveryDismiss = composeRule.onNodeWithContentDescription(resString(R.string.compose_close))
        val errorDismiss = composeRule.onNodeWithContentDescription(resString(R.string.compose_dismiss_error))
        val removeQuoted = composeRule.onNodeWithContentDescription(resString(R.string.compose_remove_quoted))

        recoveryDismiss.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        errorDismiss.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        removeQuoted.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(1, recoveryDismissClicks)
        assertEquals(1, errorDismissClicks)
        assertEquals(1, removeQuotedClicks)
    }

    @Test
    fun threadDraftEditAndBlockedImagesOverflow_meet48dpInLightTheme() {
        assertThreadDraftAndRemoteImagesTouchTargets(ThemePreference.LIGHT)
    }

    @Test
    fun threadDraftEditAndBlockedImagesOverflow_meet48dpInDarkTheme() {
        assertThreadDraftAndRemoteImagesTouchTargets(ThemePreference.DARK)
    }

    private fun assertThreadDraftAndRemoteImagesTouchTargets(themePreference: ThemePreference) {
        var editDraftClicks = 0
        var alwaysAllowClicks = 0
        val draftEmail =
            EmailSummary(
                id = "draft-1",
                accountId = "acc-1",
                threadId = "t-1",
                subject = "Inline draft",
                from = listOf(Address("Alex", "alex@puremail.app")),
                to = listOf(Address("Maya", "maya@studio.co")),
                preview = "Draft preview",
                receivedAt = 1_765_850_000_000.0,
                isDraft = true,
            )
        val body =
            RenderedBody(
                html = null,
                text = "Draft message body",
                hasRemoteContent = true,
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = themePreference) {
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    MessageCard(
                        email = draftEmail,
                        threadSubject = "Inline draft",
                        body = body,
                        bodyMeta = null,
                        isExpanded = true,
                        canCollapse = false,
                        isBodyLoading = false,
                        allowRemoteImages = false,
                        isUnsubscribing = false,
                        isUnsubscribed = false,
                        inviteAnswer = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        hapticsEnabled = false,
                        isParentScrollingProvider = { false },
                        onToggleExpand = {},
                        onOpenCategory = {},
                        onOpenDeliveryCadence = {},
                        onAllowRemoteImages = {},
                        onAlwaysAllowRemoteImagesFromSender = { alwaysAllowClicks++ },
                        onUnsubscribe = {},
                        onAnswerInvite = {},
                        onOpenAttachment = {},
                        onReply = {},
                        onReplyAll = {},
                        onForward = {},
                        onPrint = {},
                        onExportSource = {},
                        onEditDraft = { editDraftClicks++ },
                    )
                }
            }
        }

        val editDraftNode = composeRule.onNodeWithContentDescription(resString(R.string.thread_cd_edit_draft))
        val remoteImagesOverflowNode = composeRule.onNodeWithContentDescription(resString(R.string.thread_cd_more_options))

        editDraftNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        remoteImagesOverflowNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()

        composeRule
            .onNodeWithText(resString(R.string.thread_always_show_remote_images_from_sender))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, editDraftClicks)
        assertEquals(1, alwaysAllowClicks)
    }

    @Test
    fun inboxThreadRowChips_meet48dpInLightThemeAndStayCompactInSelectionMode() {
        assertInboxThreadRowChipTouchTargets(ThemePreference.LIGHT)
    }

    @Test
    fun inboxThreadRowChips_meet48dpInDarkThemeAndStayCompactInSelectionMode() {
        assertInboxThreadRowChipTouchTargets(ThemePreference.DARK)
    }

    private fun assertInboxThreadRowChipTouchTargets(themePreference: ThemePreference) {
        var copiedCode: String? = null
        var openedAttachment: String? = null
        var overflowClicks = 0
        var badgeRowClicks = 0

        val otpEmail =
            EmailSummary(
                id = "e-otp",
                accountId = "acc-1",
                threadId = "t-otp",
                subject = "Your sign-in verification code",
                from = listOf(Address("GitHub", "noreply@github.com")),
                preview = "Your verification code is 482910. This code will expire in 10 minutes.",
                receivedAt = 1_765_850_000_000.0,
            )
        val otpThread =
            ThreadSummary(
                key = "k-otp",
                threadId = "t-otp",
                mailboxId = "INBOX",
                accountId = "acc-1",
                latest = otpEmail,
                messageCount = 1,
                unreadCount = 1,
                isFlagged = false,
                hasAttachment = false,
                lastReceivedAt = otpEmail.receivedAt,
                category = Category.PRIMARY,
            )

        val attachmentsEmail =
            EmailSummary(
                id = "e-att",
                accountId = "acc-1",
                threadId = "t-att",
                subject = "Q4 invoice and receipt",
                from = listOf(Address("Stripe Billing", "billing@stripe.com")),
                preview = "Attached are your itemized Q4 statement and receipt.",
                receivedAt = 1_765_850_000_000.0,
            )
        val attachments =
            listOf(
                ThreadAttachmentPreview(
                    emailId = "e-att",
                    index = 0,
                    filename = "Q4_Report.pdf",
                    mimeType = "application/pdf",
                    size = 1024.0,
                ),
                ThreadAttachmentPreview(
                    emailId = "e-att",
                    index = 1,
                    filename = "Receipt_12.png",
                    mimeType = "image/png",
                    size = 512.0,
                ),
                ThreadAttachmentPreview(
                    emailId = "e-att",
                    index = 2,
                    filename = "Summary.csv",
                    mimeType = "text/csv",
                    size = 256.0,
                ),
            )
        val attachmentsThread =
            ThreadSummary(
                key = "k-att",
                threadId = "t-att",
                mailboxId = "INBOX",
                accountId = "acc-1",
                latest = attachmentsEmail,
                messageCount = 1,
                unreadCount = 1,
                isFlagged = false,
                hasAttachment = true,
                attachments = attachments,
                lastReceivedAt = attachmentsEmail.receivedAt,
                category = Category.PRIMARY,
            )

        val badgeOnlyEmail =
            EmailSummary(
                id = "e-badge",
                accountId = "acc-1",
                threadId = "t-badge",
                subject = "Design deck attached",
                from = listOf(Address("Maya", "maya@studio.co")),
                preview = "Sharing the latest deck.",
                receivedAt = 1_765_850_000_000.0,
            )
        val badgeOnlyThread =
            ThreadSummary(
                key = "k-badge",
                threadId = "t-badge",
                mailboxId = "INBOX",
                accountId = "acc-1",
                latest = badgeOnlyEmail,
                messageCount = 1,
                unreadCount = 0,
                isFlagged = false,
                hasAttachment = true,
                attachments = emptyList(),
                lastReceivedAt = badgeOnlyEmail.receivedAt,
                category = Category.PRIMARY,
            )

        val selectionEmail =
            EmailSummary(
                id = "e-sel",
                accountId = "acc-1",
                threadId = "t-sel",
                subject = "Selected attachment thread",
                from = listOf(Address("Linear", "notifications@linear.app")),
                preview = "Selection mode row.",
                receivedAt = 1_765_850_000_000.0,
            )
        val selectionThread =
            ThreadSummary(
                key = "k-sel",
                threadId = "t-sel",
                mailboxId = "INBOX",
                accountId = "acc-1",
                latest = selectionEmail,
                messageCount = 1,
                unreadCount = 0,
                isFlagged = false,
                hasAttachment = true,
                attachments =
                    listOf(
                        ThreadAttachmentPreview(
                            emailId = "e-sel",
                            index = 0,
                            filename = "SelectedSpec.pdf",
                            mimeType = "application/pdf",
                            size = 2048.0,
                        ),
                    ),
                lastReceivedAt = selectionEmail.receivedAt,
                category = Category.PRIMARY,
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = themePreference) {
                Column(
                    modifier =
                        Modifier
                            .width(411.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    ThreadRow(
                        thread = otpThread,
                        isSelected = false,
                        isSelectionMode = false,
                        accountDotColor = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        swipeLeftAction = SwipeAction.ARCHIVE,
                        swipeRightAction = SwipeAction.MARK_READ,
                        hapticsEnabled = false,
                        onClick = {},
                        onLongClick = {},
                        onToggleFlag = {},
                        onSwipeAction = {},
                        onCopyVerificationCode = { copiedCode = it },
                    )
                    ThreadRow(
                        thread = attachmentsThread,
                        isSelected = false,
                        isSelectionMode = false,
                        accountDotColor = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        swipeLeftAction = SwipeAction.ARCHIVE,
                        swipeRightAction = SwipeAction.MARK_READ,
                        hapticsEnabled = false,
                        onClick = {},
                        onLongClick = {},
                        onToggleFlag = {},
                        onSwipeAction = {},
                        onOpenAttachment = { _, attachment, _ -> openedAttachment = attachment.filename },
                        onShowAttachments = { overflowClicks++ },
                    )
                    ThreadRow(
                        thread = badgeOnlyThread,
                        isSelected = false,
                        isSelectionMode = false,
                        accountDotColor = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        swipeLeftAction = SwipeAction.ARCHIVE,
                        swipeRightAction = SwipeAction.MARK_READ,
                        hapticsEnabled = false,
                        onClick = { badgeRowClicks++ },
                        onLongClick = {},
                        onToggleFlag = {},
                        onSwipeAction = {},
                    )
                    ThreadRow(
                        thread = selectionThread,
                        isSelected = true,
                        isSelectionMode = true,
                        accountDotColor = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        swipeLeftAction = SwipeAction.ARCHIVE,
                        swipeRightAction = SwipeAction.MARK_READ,
                        hapticsEnabled = false,
                        onClick = {},
                        onLongClick = {},
                        onToggleFlag = {},
                        onSwipeAction = {},
                        onOpenAttachment = { _, _, _ -> },
                    )
                }
            }
        }

        val otpChip = composeRule.onNodeWithText("482910")
        val previewChip = composeRule.onNodeWithText("Q4_Report")
        val secondPreviewChip = composeRule.onNodeWithText("Receipt_12")
        val overflowChip = composeRule.onNodeWithText("+1")
        val badgeChip = composeRule.onNodeWithText(resString(R.string.inbox_attachment_badge))

        otpChip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        previewChip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        secondPreviewChip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        overflowChip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        badgeChip.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()

        val firstBounds = previewChip.getUnclippedBoundsInRoot()
        val secondBounds = secondPreviewChip.getUnclippedBoundsInRoot()
        val overflowBounds = overflowChip.getUnclippedBoundsInRoot()
        val chipsSeparated =
            secondBounds.left >= firstBounds.right || secondBounds.top >= firstBounds.bottom
        assertTrue("Adjacent attachment chips must not overlap", chipsSeparated)
        val overflowSeparated =
            overflowBounds.left >= secondBounds.right || overflowBounds.top >= secondBounds.bottom
        assertTrue("Overflow pill must not overlap adjacent chip", overflowSeparated)

        assertEquals("482910", copiedCode)
        assertEquals("Q4_Report.pdf", openedAttachment)
        assertEquals(1, overflowClicks)
        assertEquals(1, badgeRowClicks)

        // Selection mode renders lightweight non-clickable attachment chip without 48dp expansion
        val selectionChipBounds =
            composeRule
                .onNodeWithText("SelectedSpec", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected non-clickable selection-mode chip height < 48.dp, got ${selectionChipBounds.height}",
            selectionChipBounds.height < 48.dp,
        )
    }

    @Test
    fun stationeryCompactChipHitTarget_expandsOnlyWhenClickable() {
        var clicks = 0
        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                Column {
                    StationeryCompactChipHitTarget(
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        onClick = { clicks++ },
                    ) {
                        Text(
                            text = "Clickable",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                    StationeryCompactChipHitTarget(
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onClick = null,
                    ) {
                        Text(
                            text = "StaticBadge",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        val clickableNode = composeRule.onNodeWithText("Clickable")
        clickableNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, clicks)

        val staticBounds = composeRule.onNodeWithText("StaticBadge").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected non-clickable chip height < 48.dp, got ${staticBounds.height}",
            staticBounds.height < 48.dp,
        )
    }

    @Test
    fun stationerySurfaceTokens_borderlessInLightAndDistinctInPureDark() {
        var lightBorder: androidx.compose.foundation.BorderStroke? = null
        var lightNestedInput = Color.Unspecified
        var lightActivePill = Color.Unspecified
        var lightLowest = Color.Unspecified

        var pureDarkBorder: androidx.compose.foundation.BorderStroke? = null
        var pureDarkBackground = Color.Unspecified
        var pureDarkCard = Color.Unspecified
        var pureDarkNestedInput = Color.Unspecified
        var pureDarkTrack = Color.Unspecified
        var pureDarkActivePill = Color.Unspecified

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = ThemePreference.LIGHT, pureDark = false) {
                lightBorder = thingsPaperBorder()
                lightNestedInput = thingsNestedInputContainerColor()
                lightActivePill = thingsSegmentedActivePillContainerColor()
                lightLowest = MaterialTheme.colorScheme.surfaceContainerLowest
            }
            WithFontScale(fontScale = 1.0f, themePreference = ThemePreference.DARK, pureDark = true) {
                pureDarkBorder = thingsPaperBorder()
                pureDarkBackground = MaterialTheme.colorScheme.background
                pureDarkCard = MaterialTheme.colorScheme.surfaceContainerLow
                pureDarkNestedInput = thingsNestedInputContainerColor()
                pureDarkTrack = MaterialTheme.colorScheme.surfaceContainerHigh
                pureDarkActivePill = thingsSegmentedActivePillContainerColor()
            }
        }

        assertNull("Light mode cards must not draw a border", lightBorder)
        assertEquals(lightLowest, lightNestedInput)
        assertEquals(lightLowest, lightActivePill)

        assertNotNull("Pure Dark cards must draw a 0.5dp hairline border", pureDarkBorder)
        assertEquals(0.5.dp, pureDarkBorder?.width)
        assertEquals(Color(0xFF000000), pureDarkBackground)
        assertEquals(Color(0xFF111214), pureDarkCard)
        assertNotEquals("Nested input must stay distinct from Pure Dark card", pureDarkCard, pureDarkNestedInput)
        assertNotEquals("Nested input must not collapse to pure black", Color(0xFF000000), pureDarkNestedInput)
        assertNotEquals("Active segmented pill must stay distinct from track", pureDarkTrack, pureDarkActivePill)
        assertNotEquals("Active segmented pill must not collapse to pure black", Color(0xFF000000), pureDarkActivePill)
    }

    @Test
    fun actionToggleRow_togglesOnLabelTapAndExposesCheckboxSemantics() {
        composeRule.setContent {
            WithFontScale(fontScale = 1.0f, themePreference = ThemePreference.DARK, pureDark = true) {
                var checked by remember { mutableStateOf(false) }
                EditorSectionCard(title = "Actions") {
                    ActionToggleRow(
                        label = "Mark as read",
                        checked = checked,
                        onCheckedChange = { checked = it },
                    )
                }
            }
        }

        val rowNode = composeRule.onNodeWithText("Mark as read")
        rowNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
            .assertIsOn()
    }

    @Test
    fun settingsTargets_dragHandleAlertBellAndSignatureControls_meet48dpAtStandardFontScale() {
        assertSettingsControlsTouchTargets(fontScale = 1.0f)
    }

    @Test
    fun settingsTargets_dragHandleAlertBellAndSignatureControls_meet48dpAtLargeFontScale() {
        assertSettingsControlsTouchTargets(fontScale = 1.3f)
    }

    private fun assertSettingsControlsTouchTargets(fontScale: Float) {
        var alertClicks = 0
        var formatClicks = 0
        var selectedPlacement = SignaturePlacement.ABOVE_QUOTE

        val sampleRule =
            InboxRule(
                id = "rule-1",
                name = "Receipts with PDFs",
                enabled = true,
            )
        val sampleMailbox =
            Mailbox(
                id = "mb-finance",
                accountId = "acc-1",
                name = "Finance",
                depth = 0,
                syncInBackground = true,
                notifyNewMail = true,
            )

        composeRule.setContent {
            WithFontScale(fontScale = fontScale, themePreference = ThemePreference.DARK, pureDark = true) {
                var placement by remember { mutableStateOf(SignaturePlacement.ABOVE_QUOTE) }
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    InboxRuleCard(
                        rule = sampleRule,
                        conditionSummary = "Match all: From contains billing@stripe.com",
                        actionSummary = "Move to Finance · Mark as read",
                        hasMissingFolder = false,
                        isDragging = false,
                        dragOffsetY = 0f,
                        accessibilityActions = emptyList(),
                        onClick = {},
                        onToggleEnabled = {},
                        onDragStart = {},
                        onDragDelta = {},
                        onDragEnd = {},
                    )
                    CustomFolderSyncRow(
                        mailbox = sampleMailbox,
                        onToggleSync = {},
                        onToggleAlerts = { alertClicks++ },
                    )
                    SignatureFormatButton(
                        icon = Icons.Rounded.FormatBold,
                        contentDescription = resString(R.string.compose_format_bold),
                        active = false,
                        onClick = { formatClicks++ },
                    )
                    SignaturePlacementSegmentedControl(
                        selectedPlacement = placement,
                        onSelectPlacement = {
                            placement = it
                            selectedPlacement = it
                        },
                    )
                }
            }
        }

        val dragHandle = composeRule.onNodeWithContentDescription(resString(R.string.inbox_rules_reorder_handle))
        dragHandle.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val alertBell =
            composeRule.onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(
                    R.string.account_sync_folder_toggle_alerts_cd,
                    sampleMailbox.name,
                ),
            )
        alertBell.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, alertClicks)

        val boldButton = composeRule.onNodeWithContentDescription(resString(R.string.compose_format_bold))
        boldButton.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, formatClicks)

        val aboveSegment = composeRule.onNodeWithText(resString(R.string.account_signature_above_quote))
        val belowSegment = composeRule.onNodeWithText(resString(R.string.account_signature_below_quote))
        aboveSegment.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        belowSegment.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(SignaturePlacement.BELOW_QUOTE, selectedPlacement)
    }

    @Test
    fun composeChipAndReminderTargets_meet48dpAtStandardFontScale() {
        assertComposeChipAndReminderTouchTargets(fontScale = 1.0f)
    }

    @Test
    fun composeChipAndReminderTargets_meet48dpAtLargeFontScale() {
        assertComposeChipAndReminderTouchTargets(fontScale = 1.3f)
    }

    private fun assertComposeChipAndReminderTouchTargets(fontScale: Float) {
        var removedRecipient: String? = null
        var removedReminder = 0
        var toggledQuoted = 0
        var removedAttachment = 0

        val recipient = Address("Maya", "maya@studio.co")
        val attachment =
            OutgoingAttachment(
                path = "/tmp/Q4_Report.pdf",
                filename = "Q4_Report.pdf",
                mimeType = "application/pdf",
            )

        composeRule.setContent {
            WithFontScale(fontScale = fontScale, themePreference = ThemePreference.DARK, pureDark = true) {
                val quotedState = rememberTextFieldState("On Mon, Maya wrote:\n> Notes")
                var showQuoted by remember { mutableStateOf(false) }
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    RecipientChipRow(
                        label = resString(R.string.compose_field_to),
                        recipients = listOf(recipient),
                        input = "",
                        onInputChange = {},
                        onCommit = {},
                        onRemove = { removedRecipient = it },
                    )
                    ComposeFollowUpChip(
                        formattedTime = "Tomorrow 09:00",
                        onClick = {},
                        onRemove = { removedReminder++ },
                    )
                    ComposeQuotedTextCard(
                        quotedFieldState = quotedState,
                        showQuoted = showQuoted,
                        onToggleShowQuoted = {
                            toggledQuoted++
                            showQuoted = !showQuoted
                        },
                        onRemoveQuoted = {},
                    )
                    ComposeAttachmentChip(
                        attachment = attachment,
                        sizeBytes = 2048L,
                        onInspect = {},
                        onRemove = { removedAttachment++ },
                    )
                }
            }
        }

        val removeRecipientNode =
            composeRule.onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(
                    R.string.compose_remove_recipient,
                    recipient.email,
                ),
            )
        removeRecipientNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(recipient.email, removedRecipient)

        val removeReminderNode = composeRule.onNodeWithContentDescription(resString(R.string.compose_follow_up_remove))
        removeReminderNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, removedReminder)

        val showQuotedNode = composeRule.onNodeWithText(resString(R.string.compose_show_quoted))
        showQuotedNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, toggledQuoted)

        val hideQuotedNode = composeRule.onNodeWithText(resString(R.string.compose_hide_quoted))
        hideQuotedNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val removeAttachmentNode =
            composeRule.onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(
                    R.string.compose_remove_attachment_named,
                    attachment.filename,
                ),
            )
        removeAttachmentNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, removedAttachment)
    }

    @Test
    fun composeInspectTargets_meet48dpAndDoNotOverlapRemoveTargets() {
        var inspectedRecipient: Address? = null
        var inspectedAttachment = 0

        val recipient = Address("Maya", "maya@studio.co")
        val attachment =
            OutgoingAttachment(
                path = "/tmp/Q4_Report.pdf",
                filename = "Q4_Report.pdf",
                mimeType = "application/pdf",
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                Column(modifier = Modifier.width(360.dp)) {
                    RecipientChipRow(
                        label = resString(R.string.compose_field_to),
                        recipients = listOf(recipient),
                        input = "",
                        onInputChange = {},
                        onCommit = {},
                        onRemove = {},
                        onInspect = { inspectedRecipient = it },
                    )
                    ComposeAttachmentChip(
                        attachment = attachment,
                        sizeBytes = 2048L,
                        onInspect = { inspectedAttachment++ },
                        onRemove = {},
                    )
                }
            }
        }

        val inspectRecipientNode = composeRule.onNodeWithText("Maya")
        val removeRecipientNode =
            composeRule.onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(
                    R.string.compose_remove_recipient,
                    recipient.email,
                ),
            )
        inspectRecipientNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(recipient, inspectedRecipient)
        assertTrue(
            "Recipient remove target must not overlap inspect target",
            removeRecipientNode.getUnclippedBoundsInRoot().left >=
                inspectRecipientNode.getUnclippedBoundsInRoot().right,
        )

        val inspectAttachmentNode = composeRule.onNodeWithText("Q4_Report")
        val removeAttachmentNode =
            composeRule.onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(
                    R.string.compose_remove_attachment_named,
                    attachment.filename,
                ),
            )
        inspectAttachmentNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, inspectedAttachment)
        assertTrue(
            "Attachment remove target must not overlap inspect target",
            removeAttachmentNode.getUnclippedBoundsInRoot().left >=
                inspectAttachmentNode.getUnclippedBoundsInRoot().right,
        )
    }

    @Test
    fun threadActions_expandRecipientsLoadRemoteImagesAndUnsubscribe_meet48dpAndRoleButton() {
        var allowRemoteClicks = 0
        var unsubscribeClicks = 0

        val email =
            EmailSummary(
                id = "msg-1",
                accountId = "acc-1",
                threadId = "t-1",
                subject = "Weekly newsletter",
                from = listOf(Address("PureMail Digest", "digest@puremail.app")),
                to = listOf(Address("Alex", "alex@puremail.app")),
                preview = "Weekly summary",
                receivedAt = 1_765_850_000_000.0,
            )
        val remoteImagesBody =
            RenderedBody(
                html = null,
                text = "Newsletter body",
                hasRemoteContent = true,
            )
        val unsubscribeBody =
            RenderedBody(
                html = null,
                text = "Mailing list body",
                hasRemoteContent = false,
                unsubscribe = Unsubscribe(httpsUrl = "https://example.com/unsub", oneClick = true),
            )

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    MessageCard(
                        email = email,
                        threadSubject = "Weekly newsletter",
                        body = remoteImagesBody,
                        bodyMeta = null,
                        isExpanded = true,
                        canCollapse = false,
                        isBodyLoading = false,
                        allowRemoteImages = false,
                        isUnsubscribing = false,
                        isUnsubscribed = false,
                        inviteAnswer = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        hapticsEnabled = false,
                        isParentScrollingProvider = { false },
                        onToggleExpand = {},
                        onOpenCategory = {},
                        onOpenDeliveryCadence = {},
                        onAllowRemoteImages = { allowRemoteClicks++ },
                        onAlwaysAllowRemoteImagesFromSender = null,
                        onUnsubscribe = {},
                        onAnswerInvite = {},
                        onOpenAttachment = {},
                        onReply = {},
                        onReplyAll = {},
                        onForward = {},
                        onPrint = {},
                        onExportSource = {},
                    )
                    MessageCard(
                        email = email.copy(id = "msg-2"),
                        threadSubject = "Mailing list",
                        body = unsubscribeBody,
                        bodyMeta = null,
                        isExpanded = true,
                        canCollapse = false,
                        isBodyLoading = false,
                        allowRemoteImages = true,
                        isUnsubscribing = false,
                        isUnsubscribed = false,
                        inviteAnswer = null,
                        showContactPicture = false,
                        timeFormat = TimeFormatPreference.H24,
                        hapticsEnabled = false,
                        isParentScrollingProvider = { false },
                        onToggleExpand = {},
                        onOpenCategory = {},
                        onOpenDeliveryCadence = {},
                        onAllowRemoteImages = {},
                        onAlwaysAllowRemoteImagesFromSender = null,
                        onUnsubscribe = { unsubscribeClicks++ },
                        onAnswerInvite = {},
                        onOpenAttachment = {},
                        onReply = {},
                        onReplyAll = {},
                        onForward = {},
                        onPrint = {},
                        onExportSource = {},
                    )
                }
            }
        }

        composeRule
            .onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
                    androidx.compose.ui.test
                        .hasContentDescription(resString(R.string.thread_cd_toggle_recipients)),
            )[0]
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithText(resString(R.string.thread_load_remote_images))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, allowRemoteClicks)

        composeRule
            .onNodeWithText(resString(R.string.thread_unsubscribe))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, unsubscribeClicks)
    }

    @Test
    fun patchedButtonsAndSecurityProtocolSelector_meet48dpTouchTargets() {
        var selectedSecurity = Security.TLS
        var configureClicks = 0

        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                var security by remember { mutableStateOf(Security.TLS) }
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    SecuritySelectorRow(
                        selected = security,
                        onSelect = {
                            security = it
                            selectedSecurity = it
                        },
                    )
                    BackgroundOptionCard(
                        selected = true,
                        icon = Icons.Rounded.CloudSync,
                        title = "UnifiedPush Relay",
                        badge = "Recommended",
                        description = "Instant push notifications",
                        statusLabel = "Not configured",
                        statusPositive = false,
                        actionLabel = "Configure",
                        onActionClick = { configureClicks++ },
                        onClick = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.account_security_tls))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(resString(R.string.account_security_starttls))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(Security.START_TLS, selectedSecurity)

        composeRule
            .onNodeWithText("Configure")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, configureClicks)
    }

    @Test
    fun onboardingImportBackupButton_meets48dpTouchTarget() {
        var importClicks = 0
        composeRule.setContent {
            WithFontScale(fontScale = 1.0f) {
                OnboardingScreen(
                    onSelectProvider = {},
                    onImportBackup = { importClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithText(resString(R.string.onboarding_import_backup))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, importClicks)
    }
}
