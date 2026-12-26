package top.xihale.puremail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.compose.ComposeTopBarActions
import top.xihale.puremail.feature.compose.ContactsPermissionBanner
import top.xihale.puremail.feature.compose.RecipientChipRow
import top.xihale.puremail.feature.inbox.ThreadRow
import top.xihale.puremail.feature.mailboxes.AggregateSyncState
import top.xihale.puremail.feature.mailboxes.SyncStatusPill
import top.xihale.puremail.feature.outbox.OutboxMessageCard
import top.xihale.puremail.feature.settings.PerAccountNotificationCard
import top.xihale.puremail.feature.thread.NotSpamUnblockDialog
import top.xihale.puremail.feature.thread.SpamWarningBanner
import top.xihale.puremail.feature.thread.ThreadSubjectHeader
import top.xihale.puremail.theme.PureMailTheme
import top.xihale.puremail.ui.icons.ExpandMore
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

        val discardNode = composeRule.onNodeWithContentDescription(resString(R.string.compose_discard_draft))
        val scheduleNode = composeRule.onNodeWithContentDescription(resString(R.string.compose_schedule_send_options))
        val sendNode = composeRule.onNodeWithText(resString(R.string.compose_send))

        discardNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        scheduleNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        sendNode.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val scheduleBounds = scheduleNode.getUnclippedBoundsInRoot()
        val sendBounds = sendNode.getUnclippedBoundsInRoot()
        val horizontalGap = sendBounds.left - scheduleBounds.right
        assertTrue(
            "Expected >= 8.dp gap between Schedule Send and Send, got $horizontalGap",
            horizontalGap >= 8.dp,
        )

        scheduleNode.performClick()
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
                                    isExpanded = true,
                                    notificationsEnabled = true,
                                    enabledCategories = setOf(Category.PRIMARY),
                                    silentCategories = emptySet(),
                                    onToggleExpand = {},
                                    onToggleMuted = {},
                                    onOpenCategoryChannel = {},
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
        composeRule.onNodeWithText(resString(R.string.category_primary)).assertHeightIsAtLeast(48.dp)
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
}
