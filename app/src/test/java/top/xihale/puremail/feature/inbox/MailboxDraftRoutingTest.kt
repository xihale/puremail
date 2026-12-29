package top.xihale.puremail.feature.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.feature.search.SearchScope
import top.xihale.puremail.feature.search.toSearchScope

class MailboxDraftRoutingTest {
    private val sampleThread =
        ThreadSummary(
            key = "mb-2-drafts:thr-42",
            threadId = "thr-42",
            accountId = "acc-2",
            mailboxId = "mb-2-drafts",
            latest =
                EmailSummary(
                    id = "email-99",
                    accountId = "acc-2",
                    threadId = "thr-42",
                    subject = "Draft proposal",
                    from = listOf(Address("Alex", "alex@work.io")),
                    to = listOf(Address("Team", "team@work.io")),
                    preview = "Work in progress...",
                    receivedAt = 1_765_850_000_000.0,
                    isSeen = true,
                    isDraft = true,
                ),
            messageCount = 1,
            unreadCount = 0,
            hasAttachment = false,
            isFlagged = false,
            lastReceivedAt = 1_765_850_000_000.0,
            category = Category.PRIMARY,
        )

    private fun mailboxWithRole(role: MailboxRole): Mailbox =
        Mailbox(
            id = "mb-${role.name.lowercase()}",
            accountId = "acc-1",
            name = role.name,
            depth = 0,
            role = role,
        )

    @Test
    fun isDraftsThreadScopeIsTrueForUnifiedDraftsAndDraftsMailboxOnly() {
        assertTrue(isDraftsThreadScope(ThreadScope.UnifiedDrafts, currentMailbox = null))
        assertTrue(isDraftsThreadScope(ThreadScope.Mailbox("mb-drafts"), currentMailbox = mailboxWithRole(MailboxRole.DRAFTS)))
        assertFalse(isDraftsThreadScope(ThreadScope.Mailbox("mb-inbox"), currentMailbox = mailboxWithRole(MailboxRole.INBOX)))
        assertFalse(isDraftsThreadScope(ThreadScope.Unified, currentMailbox = null))
        assertFalse(isDraftsThreadScope(ThreadScope.UnifiedSent, currentMailbox = null))
        assertFalse(isDraftsThreadScope(ThreadScope.UnifiedStarred, currentMailbox = null))
        assertFalse(isDraftsThreadScope(ThreadScope.UnifiedAllMail, currentMailbox = null))
    }

    @Test
    fun tappingServerDraftInUnifiedDraftsInvokesOnEditDraftInsteadOfOnOpenThread() {
        var editedDraft: List<String>? = null
        var openedThread = false
        var toggledKey: String? = null

        dispatchMailboxThreadClick(
            thread = sampleThread,
            isSelectionMode = false,
            isDraftsScope = isDraftsThreadScope(ThreadScope.UnifiedDrafts, currentMailbox = null),
            onToggleSelection = { toggledKey = it },
            onEditDraft = { draftEmailId, accountId, threadId, mailboxId ->
                editedDraft = listOf(draftEmailId, accountId, threadId, mailboxId)
            },
            onOpenThread = { openedThread = true },
        )

        assertEquals(listOf("email-99", "acc-2", "thr-42", "mb-2-drafts"), editedDraft)
        assertFalse(openedThread)
        assertNull(toggledKey)
    }

    @Test
    fun selectionModeTakesPrecedenceOverDraftEditing() {
        var editedDraft = false
        var openedThread = false
        var toggledKey: String? = null

        dispatchMailboxThreadClick(
            thread = sampleThread,
            isSelectionMode = true,
            isDraftsScope = true,
            onToggleSelection = { toggledKey = it },
            onEditDraft = { _, _, _, _ -> editedDraft = true },
            onOpenThread = { openedThread = true },
        )

        assertEquals(sampleThread.key, toggledKey)
        assertFalse(editedDraft)
        assertFalse(openedThread)
    }

    @Test
    fun nonDraftsScopeInvokesOnOpenThread() {
        var editedDraft = false
        var openedThread = false

        dispatchMailboxThreadClick(
            thread = sampleThread,
            isSelectionMode = false,
            isDraftsScope = isDraftsThreadScope(ThreadScope.UnifiedSent, currentMailbox = null),
            onToggleSelection = {},
            onEditDraft = { _, _, _, _ -> editedDraft = true },
            onOpenThread = { openedThread = true },
        )

        assertTrue(openedThread)
        assertFalse(editedDraft)
    }

    @Test
    fun threadScopeMapsToExpectedSearchScope() {
        assertEquals(SearchScope.AllMail, ThreadScope.Unified.toSearchScope())
        assertEquals(SearchScope.AllMail, ThreadScope.UnifiedAllMail.toSearchScope())
        assertEquals(SearchScope.UnifiedStarred, ThreadScope.UnifiedStarred.toSearchScope())
        assertEquals(SearchScope.UnifiedRole(MailboxRole.SENT), ThreadScope.UnifiedSent.toSearchScope())
        assertEquals(SearchScope.UnifiedRole(MailboxRole.DRAFTS), ThreadScope.UnifiedDrafts.toSearchScope())
        assertEquals(SearchScope.SingleMailbox("mb-7"), ThreadScope.Mailbox("mb-7").toSearchScope())
    }
}
