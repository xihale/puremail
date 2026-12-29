package top.xihale.puremail.feature.mailboxes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadScope

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp")
class MailboxesDrawerContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val accounts =
        listOf(
            Account(
                id = "acc-1",
                email = "alex@personal.dev",
                displayName = "Personal",
                username = "alex@personal.dev",
                imap = ServerEndpoint("imap.personal.dev", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.personal.dev", 465, Security.TLS),
                color = 0xFF2D7FF9L,
                authentication = Authentication.PASSWORD,
            ),
            Account(
                id = "acc-2",
                email = "alex@work.io",
                displayName = "Work",
                username = "alex@work.io",
                imap = ServerEndpoint("imap.work.io", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.work.io", 587, Security.START_TLS),
                color = 0xFF219A8FL,
                authentication = Authentication.GOOGLE,
            ),
        )

    private val mailboxes =
        listOf(
            Mailbox(
                id = "mb-1-inbox",
                accountId = "acc-1",
                name = "INBOX",
                depth = 0,
                role = MailboxRole.INBOX,
                unreadCount = 4,
                totalCount = 12,
            ),
            Mailbox(
                id = "mb-1-drafts",
                accountId = "acc-1",
                name = "Drafts",
                depth = 0,
                role = MailboxRole.DRAFTS,
                unreadCount = 0,
                totalCount = 2,
            ),
            Mailbox(
                id = "mb-2-inbox",
                accountId = "acc-2",
                name = "INBOX",
                depth = 0,
                role = MailboxRole.INBOX,
                unreadCount = 3,
                totalCount = 8,
            ),
            Mailbox(
                id = "mb-2-drafts",
                accountId = "acc-2",
                name = "Drafts",
                depth = 0,
                role = MailboxRole.DRAFTS,
                unreadCount = 0,
                totalCount = 5,
            ),
        )

    @Test
    fun drawerTopSectionRendersUnifiedSmartFoldersInExpectedOrderAndDispatchesScopes() {
        val selectedScopes = mutableListOf<ThreadScope>()
        var outboxOpened = false

        composeRule.setContent {
            MaterialTheme {
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Open)
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                    drawerContent = {
                        MailboxesDrawerContent(
                            drawerState = drawerState,
                            accounts = accounts,
                            mailboxes = mailboxes,
                            selectedScope = ThreadScope.Unified,
                            syncStates = emptyMap(),
                            authRequiredAccountIds = emptySet(),
                            collapsedAccountIds = setOf("acc-1", "acc-2"),
                            onSelectScope = { selectedScopes.add(it) },
                            onToggleAccountCollapsed = {},
                            onReconnectAccount = {},
                            onAddAccount = {},
                            onOpenSettings = {},
                            starredCount = 11,
                            snoozedCount = 2,
                            mutedCount = 4,
                            outboxCount = 1,
                            onOpenOutbox = { outboxOpened = true },
                        )
                    },
                ) {
                    Box(modifier = Modifier.fillMaxSize())
                }
            }
        }

        val orderedLabels =
            listOf(
                "Unified Inbox",
                "Starred",
                "Sent",
                "Drafts",
                "All Mail",
                "Snoozed",
                "Muted",
                "Outbox",
            )
        val topPositions =
            orderedLabels.map { label ->
                val node = composeRule.onNodeWithText(label)
                node.assertIsDisplayed()
                node.getUnclippedBoundsInRoot().top.value
            }
        for (index in 1 until topPositions.size) {
            assertTrue(
                "Expected '${orderedLabels[index - 1]}' above '${orderedLabels[index]}', got $topPositions",
                topPositions[index - 1] < topPositions[index],
            )
        }

        // Cross-account counts: Unified Inbox unread = 4+3 = 7, Starred = 11, Drafts = 2+5 = 7, Snoozed = 2, Muted = 4, Outbox = 1.
        composeRule.onNodeWithText("11").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText("4").assertIsDisplayed()
        composeRule.onNodeWithText("1").assertIsDisplayed()

        composeRule.onNodeWithText("Starred").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Sent").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Drafts").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("All Mail").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Snoozed").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Muted").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Unified Inbox").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Outbox").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(
            listOf(
                ThreadScope.UnifiedStarred,
                ThreadScope.UnifiedSent,
                ThreadScope.UnifiedDrafts,
                ThreadScope.UnifiedAllMail,
                ThreadScope.Snoozed,
                ThreadScope.Muted,
                ThreadScope.Unified,
            ),
            selectedScopes,
        )
        assertTrue(outboxOpened)
    }

    @Test
    fun singleAccountHidesUnifiedSmartFoldersAndKeepsUnifiedInboxSnoozedMutedOutbox() {
        composeRule.setContent {
            MaterialTheme {
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Open)
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                    drawerContent = {
                        MailboxesDrawerContent(
                            drawerState = drawerState,
                            accounts = accounts.take(1),
                            mailboxes = mailboxes.filter { it.accountId == "acc-1" },
                            selectedScope = ThreadScope.Unified,
                            syncStates = emptyMap(),
                            authRequiredAccountIds = emptySet(),
                            collapsedAccountIds = setOf("acc-1"),
                            onSelectScope = {},
                            onToggleAccountCollapsed = {},
                            onReconnectAccount = {},
                            onAddAccount = {},
                            onOpenSettings = {},
                            starredCount = 5,
                            snoozedCount = 2,
                            mutedCount = 3,
                            outboxCount = 1,
                            onOpenOutbox = {},
                        )
                    },
                ) {
                    Box(modifier = Modifier.fillMaxSize())
                }
            }
        }

        composeRule.onNodeWithText("Unified Inbox").assertIsDisplayed()
        composeRule.onNodeWithText("Snoozed").assertIsDisplayed()
        composeRule.onNodeWithText("Muted").assertIsDisplayed()
        composeRule.onNodeWithText("Outbox").assertIsDisplayed()

        composeRule.onNodeWithText("Starred").assertDoesNotExist()
        composeRule.onNodeWithText("Sent").assertDoesNotExist()
        composeRule.onNodeWithText("Drafts").assertDoesNotExist()
        composeRule.onNodeWithText("All Mail").assertDoesNotExist()
    }

    @Test
    fun multiAccountUnifiedDraftsCountIncludesLocalFallbackDrafts() {
        composeRule.setContent {
            MaterialTheme {
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Open)
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                    drawerContent = {
                        MailboxesDrawerContent(
                            drawerState = drawerState,
                            accounts = accounts,
                            mailboxes = mailboxes,
                            selectedScope = ThreadScope.UnifiedDrafts,
                            syncStates = emptyMap(),
                            authRequiredAccountIds = emptySet(),
                            collapsedAccountIds = setOf("acc-1", "acc-2"),
                            onSelectScope = {},
                            onToggleAccountCollapsed = {},
                            onReconnectAccount = {},
                            onAddAccount = {},
                            onOpenSettings = {},
                            localFallbackDraftsCount = 3,
                        )
                    },
                ) {
                    Box(modifier = Modifier.fillMaxSize())
                }
            }
        }

        // Server drafts (2 + 5 = 7) + local fallback drafts (3) = 10.
        composeRule.onNodeWithText("Drafts").assertIsDisplayed()
        composeRule.onNodeWithText("10").assertIsDisplayed()
    }
}
