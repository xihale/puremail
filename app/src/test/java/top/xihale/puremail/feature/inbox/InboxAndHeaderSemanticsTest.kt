package top.xihale.puremail.feature.inbox

import android.content.Context
import android.os.Build
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadAttachmentPreview
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.mailboxes.AccountSectionHeader
import top.xihale.puremail.feature.outbox.OutboxSectionHeader
import top.xihale.puremail.feature.thread.ThreadSubjectHeader
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.haptics.PureMailHapticType
import top.xihale.puremail.ui.haptics.PureMailHaptics

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class InboxAndHeaderSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(resId: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(resId)

    private fun sampleThread(
        unreadCount: Int = 1,
        isFlagged: Boolean = false,
        remindAt: Double? = null,
        subject: String = "Weekly sync",
    ): ThreadSummary {
        val email =
            EmailSummary(
                id = "email-1",
                accountId = "acc-1",
                threadId = "thread-1",
                subject = subject,
                from = listOf(Address("Maya", "maya@studio.co")),
                preview = "Agenda notes for Thursday.",
                receivedAt = 1_765_850_000_000.0,
            )
        return ThreadSummary(
            key = "key-1",
            threadId = "thread-1",
            mailboxId = "INBOX",
            accountId = "acc-1",
            latest = email,
            messageCount = 1,
            unreadCount = unreadCount,
            isFlagged = isFlagged,
            hasAttachment = false,
            lastReceivedAt = email.receivedAt,
            category = Category.PRIMARY,
            remindAt = remindAt,
        )
    }

    private fun sampleBurstBundle(unreadCount: Int = 2): InboxListItem.BurstBundle =
        InboxListItem.BurstBundle(
            bundleId = "bundle-1",
            streamKey = "stream-github",
            streamLabel = "GitHub",
            accountId = "acc-1",
            mailboxId = "INBOX",
            windowStart = 1_765_840_000_000.0,
            windowEnd = 1_765_850_000_000.0,
            unreadCount = unreadCount,
            totalCount = 3,
            summaryRollup = "3 pull request updates",
            threads = listOf(sampleThread(unreadCount = unreadCount)),
        )

    private fun SemanticsNodeInteraction.customActionLabels(): List<String> =
        fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .map { it.label }

    private fun SemanticsNodeInteraction.invokeCustomAction(label: String) {
        val action =
            fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .first { it.label == label }
        assertTrue("Expected custom action '$label' to return true", action.action())
    }

    @Test
    fun swipeableInboxRow_exposesDeduplicatedCustomActions_suppressesInSelectionMode_andTriggersHaptics() {
        val recordedHaptics = mutableListOf<Int>()
        val recordingView =
            object : View(ApplicationProvider.getApplicationContext()) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    recordedHaptics += feedbackConstant
                    return true
                }
            }
        val haptics = PureMailHaptics(view = recordingView, enabled = true)
        val triggeredActions = mutableListOf<SwipeAction>()

        var isSelectionMode by mutableStateOf(false)
        var swipeLeftAction by mutableStateOf(SwipeAction.DELETE)
        var swipeRightAction by mutableStateOf(SwipeAction.ARCHIVE)

        composeRule.setContent {
            MaterialTheme {
                SwipeableInboxRow(
                    isSelectionMode = isSelectionMode,
                    swipeLeftAction = swipeLeftAction,
                    swipeRightAction = swipeRightAction,
                    isUnread = true,
                    haptics = haptics,
                    onSwipeAction = { triggeredActions += it },
                    backgroundContent = {},
                ) { customActionsModifier ->
                    Text(
                        text = "Row content",
                        modifier =
                            Modifier
                                .then(customActionsModifier)
                                .clickable {},
                    )
                }
            }
        }

        val archiveLabel = resString(R.string.inbox_action_archive)
        val deleteLabel = resString(R.string.inbox_action_delete)
        val rowNode = composeRule.onNodeWithText("Row content")

        assertEquals(listOf(archiveLabel, deleteLabel), rowNode.customActionLabels())

        rowNode.invokeCustomAction(archiveLabel)
        rowNode.invokeCustomAction(deleteLabel)
        assertEquals(listOf(SwipeAction.ARCHIVE, SwipeAction.DELETE), triggeredActions)
        assertEquals(
            listOf(
                PureMailHaptics.resolveHapticConstant(PureMailHapticType.CONFIRM, Build.VERSION.SDK_INT),
                PureMailHaptics.resolveHapticConstant(PureMailHapticType.REJECT, Build.VERSION.SDK_INT),
            ),
            recordedHaptics,
        )

        // Deduplicate when left and right actions match.
        swipeLeftAction = SwipeAction.ARCHIVE
        composeRule.waitForIdle()
        assertEquals(listOf(archiveLabel), rowNode.customActionLabels())

        // Suppress in selection mode.
        isSelectionMode = true
        composeRule.waitForIdle()
        assertNull(rowNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))

        // Suppress when both actions are NONE.
        isSelectionMode = false
        swipeLeftAction = SwipeAction.NONE
        swipeRightAction = SwipeAction.NONE
        composeRule.waitForIdle()
        assertNull(rowNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
    }

    @Test
    fun threadRow_exposesCustomActionsStateDescriptionAndFlagSwitchSemantics() {
        var thread by mutableStateOf(sampleThread(unreadCount = 1, isFlagged = false))
        var isSelected by mutableStateOf(false)
        var isSelectionMode by mutableStateOf(false)
        val triggeredActions = mutableListOf<SwipeAction>()
        var flagToggles = 0

        composeRule.setContent {
            MaterialTheme {
                ThreadRow(
                    thread = thread,
                    isSelected = isSelected,
                    isSelectionMode = isSelectionMode,
                    accountDotColor = null,
                    showContactPicture = false,
                    timeFormat = TimeFormatPreference.H24,
                    swipeLeftAction = SwipeAction.ARCHIVE,
                    swipeRightAction = SwipeAction.MARK_READ,
                    hapticsEnabled = false,
                    onClick = {},
                    onLongClick = {},
                    onToggleFlag = {
                        flagToggles++
                        thread = thread.copy(isFlagged = !thread.isFlagged)
                    },
                    onSwipeAction = { triggeredActions += it },
                )
            }
        }

        val markReadLabel = resString(R.string.inbox_action_mark_read)
        val markUnreadLabel = resString(R.string.inbox_action_mark_unread)
        val archiveLabel = resString(R.string.inbox_action_archive)
        val unreadLabel = resString(R.string.filter_unread)
        val flaggedLabel = resString(R.string.filter_flagged)
        val selectedLabel = resString(R.string.inbox_cd_selected)

        val rowNode = composeRule.onNode(hasText("Weekly sync", substring = true) and hasClickAction())
        rowNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, unreadLabel))
        assertEquals(listOf(markReadLabel, archiveLabel), rowNode.customActionLabels())

        rowNode.invokeCustomAction(archiveLabel)
        assertEquals(listOf(SwipeAction.ARCHIVE), triggeredActions)

        // Flag control exposes Switch role and toggles state.
        composeRule
            .onNode(isToggleable())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()
            .performClick()

        assertEquals(1, flagToggles)
        composeRule.onNode(isToggleable()).assertIsOn()
        rowNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "$unreadLabel, $flaggedLabel",
            ),
        )

        // Selected state adds Selected to stateDescription and selection mode suppresses customActions.
        isSelected = true
        isSelectionMode = true
        composeRule.waitForIdle()
        rowNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "$unreadLabel, $flaggedLabel, $selectedLabel",
            ),
        )
        assertNull(rowNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))

        // Read, unflagged, unselected thread omits stateDescription and flips MARK_READ label to Mark unread.
        isSelected = false
        isSelectionMode = false
        thread = thread.copy(unreadCount = 0, isFlagged = false)
        composeRule.waitForIdle()
        assertNull(rowNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        assertEquals(listOf(markUnreadLabel, archiveLabel), rowNode.customActionLabels())
    }

    @Test
    fun burstBundleRow_exposesCustomActionsOnMergedNode_andSuppressesInSelectionMode() {
        var isSelectionMode by mutableStateOf(false)
        val triggeredActions = mutableListOf<SwipeAction>()

        composeRule.setContent {
            MaterialTheme {
                BurstBundleRow(
                    bundle = sampleBurstBundle(unreadCount = 2),
                    isSelected = false,
                    isSelectionMode = isSelectionMode,
                    accountDotColor = null,
                    timeFormat = TimeFormatPreference.H24,
                    swipeLeftAction = SwipeAction.ARCHIVE,
                    swipeRightAction = SwipeAction.REMIND,
                    hapticsEnabled = false,
                    onClick = {},
                    onLongClick = {},
                    onSwipeAction = { triggeredActions += it },
                )
            }
        }

        val remindLabel = resString(R.string.inbox_swipe_remind)
        val archiveLabel = resString(R.string.inbox_action_archive)
        val bundleNode = composeRule.onNode(hasClickAction())

        assertEquals(listOf(remindLabel, archiveLabel), bundleNode.customActionLabels())
        bundleNode.invokeCustomAction(remindLabel)
        assertEquals(listOf(SwipeAction.REMIND), triggeredActions)

        isSelectionMode = true
        composeRule.waitForIdle()
        assertNull(bundleNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
    }

    @Test
    fun snoozedThreadCard_exposesCustomActionsOnCardNode_andSuppressesInSelectionMode() {
        var isSelectionMode by mutableStateOf(false)
        val triggeredActions = mutableListOf<SwipeAction>()

        composeRule.setContent {
            MaterialTheme {
                SnoozedThreadCard(
                    thread = sampleThread(unreadCount = 0, remindAt = 1_765_900_000_000.0, subject = "Snoozed thread"),
                    isSelected = false,
                    isSelectionMode = isSelectionMode,
                    accountDotColor = null,
                    timeFormat = TimeFormatPreference.H24,
                    swipeLeftAction = SwipeAction.DELETE,
                    swipeRightAction = SwipeAction.REPORT_SPAM,
                    hapticsEnabled = false,
                    onClick = {},
                    onLongClick = {},
                    onReschedule = {},
                    onUnsnooze = {},
                    onSwipeAction = { triggeredActions += it },
                )
            }
        }

        val spamLabel = resString(R.string.spam_action_report)
        val deleteLabel = resString(R.string.inbox_action_delete)
        val cardNode = composeRule.onNode(hasText("Snoozed thread", substring = true) and hasClickAction())

        assertEquals(listOf(spamLabel, deleteLabel), cardNode.customActionLabels())
        cardNode.invokeCustomAction(spamLabel)
        assertEquals(listOf(SwipeAction.REPORT_SPAM), triggeredActions)

        isSelectionMode = true
        composeRule.waitForIdle()
        assertNull(cardNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
    }

    @Test
    fun sectionAndListHeaders_exposeHeadingSemantics() {
        val account =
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

        composeRule.setContent {
            MaterialTheme {
                Column(
                    modifier =
                        Modifier
                            .width(360.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    SectionHeader(title = "Appearance")
                    SnoozedSectionHeader(bucket = SnoozeWakeBucket.TOMORROW)
                    OutboxSectionHeader(title = "Scheduled", count = 3)
                    AccountSectionHeader(
                        account = account,
                        avatarUrl = null,
                        isCollapsed = false,
                        onToggle = {},
                    )
                    ThreadSubjectHeader(
                        subject = "Quarterly design review",
                        isFlagged = false,
                        remindAt = null,
                        timeFormat = TimeFormatPreference.H24,
                        onToggleFlag = {},
                        onOpenRemind = {},
                        onClearRemind = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Appearance").assert(isHeading())
        composeRule.onNodeWithText(resString(R.string.snoozed_section_tomorrow)).assert(isHeading())
        composeRule.onNodeWithText("Scheduled", substring = true).assert(isHeading())
        composeRule.onNodeWithText("Alex", substring = true).assert(isHeading())
        composeRule.onNodeWithText("Quarterly design review").assert(isHeading())
        // Flag button in ThreadSubjectHeader remains a separate non-heading control.
        composeRule
            .onNodeWithContentDescription(resString(R.string.thread_cd_flag_conversation))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun pinnedSectionHeader_exposesHeadingAndExpandedCollapsedStateDescription() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            MaterialTheme {
                PinnedSectionHeader(
                    count = 2,
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                )
            }
        }

        val pinnedLabel = resString(R.string.inbox_section_pinned)
        val expandedDesc = resString(R.string.inbox_cd_pinned_expanded)
        val collapsedDesc = resString(R.string.inbox_cd_pinned_collapsed)

        val headerNode = composeRule.onNode(hasText(pinnedLabel, substring = true) and hasClickAction())
        headerNode
            .assert(isHeading())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expandedDesc))

        headerNode.performClick()
        composeRule.waitForIdle()

        headerNode
            .assert(isHeading())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, collapsedDesc))
    }

    @Test
    fun pinnedSectionHeader_disablesClickAndStateDescriptionWhenNotCollapsible() {
        var collapsible by mutableStateOf(true)
        var toggleCount = 0

        composeRule.setContent {
            MaterialTheme {
                PinnedSectionHeader(
                    count = 2,
                    expanded = true,
                    collapsible = collapsible,
                    onToggle = { toggleCount += 1 },
                )
            }
        }

        val pinnedLabel = resString(R.string.inbox_section_pinned)
        composeRule
            .onNodeWithText(pinnedLabel)
            .assert(hasClickAction())
            .performClick()
        assertEquals(1, toggleCount)

        collapsible = false
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(pinnedLabel)
            .assert(hasClickAction().not())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertEquals(1, toggleCount)
    }

    @Test
    fun threadRow_omitsPreviewWhenZeroLines_hidesAttachmentChipsInCompactMode_andPreservesStarTouchTarget() {
        val previewSnippet = "Your verification code is 482910 for PureMail sign-in."
        val attachment =
            ThreadAttachmentPreview(
                emailId = "email-1",
                index = 0,
                filename = "roadmap-q4.pdf",
                mimeType = "application/pdf",
                size = 2048.0,
            )
        val baseThread = sampleThread(unreadCount = 1, isFlagged = false)
        val threadWithCodeAndAttachment =
            baseThread.copy(
                latest = baseThread.latest.copy(preview = previewSnippet),
                hasAttachment = true,
                attachments = listOf(attachment),
            )

        var density by mutableStateOf(InboxDensity.DEFAULT)
        var previewLines by mutableIntStateOf(2)

        composeRule.setContent {
            MaterialTheme {
                ThreadRow(
                    thread = threadWithCodeAndAttachment,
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
                    density = density,
                    previewLines = previewLines,
                    onOpenAttachment = { _, _, _ -> },
                    onCopyVerificationCode = {},
                )
            }
        }

        val attachmentBadgeDesc = resString(R.string.inbox_attachment_badge)

        // Default mode shows preview, attachment chip, and verification code chip.
        composeRule.onNodeWithText(previewSnippet, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("roadmap-q4", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("482910", useUnmergedTree = true).assertIsDisplayed()

        // 0 preview lines omits the snippet text completely.
        previewLines = 0
        composeRule.waitForIdle()
        composeRule.onNodeWithText(previewSnippet, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("482910", useUnmergedTree = true).assertIsDisplayed()

        // Compact mode hides attachment chips, shows compact paperclip indicator,
        // keeps verification code chip visible, and preserves >= 48dp star touch target.
        density = InboxDensity.COMPACT
        previewLines = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithText(previewSnippet, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("roadmap-q4", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(attachmentBadgeDesc, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("482910", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNode(isToggleable())
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun burstBundleRow_rendersAcrossInboxDensities() {
        var density by mutableStateOf(InboxDensity.COMFORTABLE)

        composeRule.setContent {
            MaterialTheme {
                BurstBundleRow(
                    bundle = sampleBurstBundle(unreadCount = 2),
                    isSelected = false,
                    isSelectionMode = false,
                    accountDotColor = null,
                    timeFormat = TimeFormatPreference.H24,
                    swipeLeftAction = SwipeAction.ARCHIVE,
                    swipeRightAction = SwipeAction.MARK_READ,
                    hapticsEnabled = false,
                    onClick = {},
                    onLongClick = {},
                    onSwipeAction = {},
                    density = density,
                )
            }
        }

        val comfortableHeight =
            composeRule
                .onNode(hasText("GitHub", substring = true) and hasClickAction())
                .fetchSemanticsNode()
                .boundsInRoot
                .height

        density = InboxDensity.COMPACT
        composeRule.waitForIdle()

        val compactHeight =
            composeRule
                .onNode(hasText("GitHub", substring = true) and hasClickAction())
                .fetchSemanticsNode()
                .boundsInRoot
                .height

        assertTrue(
            "Expected Comfortable BurstBundleRow ($comfortableHeight) to be taller than Compact ($compactHeight)",
            comfortableHeight > compactHeight,
        )
    }

    @Test
    fun swipeableInboxRow_defersOutcomeHapticsWhenConfirmationRequired_andMailboxDispatchEmitsOnConfirm() {
        val recordedHaptics = mutableListOf<Int>()
        val recordingView =
            object : View(ApplicationProvider.getApplicationContext()) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    recordedHaptics += feedbackConstant
                    return true
                }
            }
        val haptics = PureMailHaptics(view = recordingView, enabled = true)
        val triggeredActions = mutableListOf<SwipeAction>()

        composeRule.setContent {
            MaterialTheme {
                SwipeableInboxRow(
                    isSelectionMode = false,
                    swipeLeftAction = SwipeAction.DELETE,
                    swipeRightAction = SwipeAction.ARCHIVE,
                    isUnread = true,
                    haptics = haptics,
                    onSwipeAction = { triggeredActions += it },
                    backgroundContent = {},
                    requiresConfirmation = { action ->
                        swipeActionRequiresConfirmation(
                            action = action,
                            confirmBeforeArchiving = true,
                            confirmBeforeDeleting = true,
                            isPermanentDelete = false,
                        )
                    },
                ) { customActionsModifier ->
                    Text(
                        text = "Guarded row",
                        modifier =
                            Modifier
                                .then(customActionsModifier)
                                .clickable {},
                    )
                }
            }
        }

        val archiveLabel = resString(R.string.inbox_action_archive)
        val deleteLabel = resString(R.string.inbox_action_delete)
        val rowNode = composeRule.onNodeWithText("Guarded row")

        rowNode.invokeCustomAction(archiveLabel)
        rowNode.invokeCustomAction(deleteLabel)
        assertEquals(listOf(SwipeAction.ARCHIVE, SwipeAction.DELETE), triggeredActions)
        assertTrue(
            "Expected zero outcome haptics before confirmation, got $recordedHaptics",
            recordedHaptics.isEmpty(),
        )

        // Dispatching through MailboxScreen's confirmation helper stays silent until confirmed.
        var pendingArchive: PendingMailboxActionConfirmation? = null
        var archiveExecuted = 0
        dispatchMailboxSwipeAction(
            action = SwipeAction.ARCHIVE,
            confirmBeforeArchiving = true,
            confirmBeforeDeleting = true,
            isPermanentDelete = false,
            count = 1,
            usePluralCountCopy = false,
            onRequireConfirmation = { pendingArchive = it },
            haptics = haptics,
            execute = { archiveExecuted++ },
        )
        assertTrue(pendingArchive != null)
        assertEquals(0, archiveExecuted)
        assertTrue(recordedHaptics.isEmpty())

        // Confirming archive emits CONFIRM haptic and runs execute().
        pendingArchive!!.onConfirm()
        assertEquals(1, archiveExecuted)
        assertEquals(
            listOf(PureMailHaptics.resolveHapticConstant(PureMailHapticType.CONFIRM, Build.VERSION.SDK_INT)),
            recordedHaptics,
        )

        // Dispatching delete stays silent on dismiss and emits REJECT on confirm.
        recordedHaptics.clear()
        var pendingDelete: PendingMailboxActionConfirmation? = null
        var deleteExecuted = 0
        dispatchMailboxSwipeAction(
            action = SwipeAction.DELETE,
            confirmBeforeArchiving = true,
            confirmBeforeDeleting = true,
            isPermanentDelete = false,
            count = 1,
            usePluralCountCopy = false,
            onRequireConfirmation = { pendingDelete = it },
            haptics = haptics,
            execute = { deleteExecuted++ },
        )
        assertTrue(pendingDelete != null)
        assertEquals(0, deleteExecuted)
        assertTrue(recordedHaptics.isEmpty())

        pendingDelete!!.onConfirm()
        assertEquals(1, deleteExecuted)
        assertEquals(
            listOf(PureMailHaptics.resolveHapticConstant(PureMailHapticType.REJECT, Build.VERSION.SDK_INT)),
            recordedHaptics,
        )
    }
}
