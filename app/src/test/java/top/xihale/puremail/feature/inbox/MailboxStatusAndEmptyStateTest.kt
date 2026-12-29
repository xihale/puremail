package top.xihale.puremail.feature.inbox

import androidx.compose.material.icons.Icons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.feature.mailboxes.mailboxIconFor
import top.xihale.puremail.ui.icons.Schedule

class MailboxStatusAndEmptyStateTest {
    @Test
    fun resolveMailboxBannerStateEnforcesStrictSevenLevelPriorityOrder() {
        val auth = InboxSyncBannerState.AuthRequired("acc-1")
        val syncError = InboxSyncBannerState.SyncError("acc-1", R.string.error_network)
        val offline = InboxSyncBannerState.Offline

        // 1. AuthRequired beats all lower-priority banners.
        assertEquals(
            MailboxBannerState.AuthRequired("acc-1"),
            resolveMailboxBannerState(
                syncBannerState = auth,
                failedSendCount = 2,
                inlineErrorMessage = "Refresh failed",
                inlineErrorMessageRes = R.string.inbox_error_sync_failed,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 2. FailedSend beats SyncError, InlineError, Offline, EmptyMailboxAction, and RemoteUnread.
        assertEquals(
            MailboxBannerState.FailedSend(2),
            resolveMailboxBannerState(
                syncBannerState = syncError,
                failedSendCount = 2,
                inlineErrorMessage = "Refresh failed",
                inlineErrorMessageRes = R.string.inbox_error_sync_failed,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 3. SyncError beats InlineError, Offline, EmptyMailboxAction, and RemoteUnread.
        assertEquals(
            MailboxBannerState.SyncError("acc-1", R.string.error_network),
            resolveMailboxBannerState(
                syncBannerState = syncError,
                failedSendCount = 0,
                inlineErrorMessage = "Refresh failed",
                inlineErrorMessageRes = R.string.inbox_error_sync_failed,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 4. InlineError beats Offline, EmptyMailboxAction, and RemoteUnread when no AuthRequired/SyncError is active.
        assertEquals(
            MailboxBannerState.InlineError(
                message = "Refresh failed",
                messageRes = R.string.inbox_error_sync_failed,
            ),
            resolveMailboxBannerState(
                syncBannerState = offline,
                failedSendCount = 0,
                inlineErrorMessage = "Refresh failed",
                inlineErrorMessageRes = R.string.inbox_error_sync_failed,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 5. Offline beats EmptyMailboxAction and RemoteUnread.
        assertEquals(
            MailboxBannerState.Offline,
            resolveMailboxBannerState(
                syncBannerState = offline,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 6. EmptyMailboxAction beats RemoteUnread.
        assertEquals(
            MailboxBannerState.EmptyMailboxAction(MailboxRole.JUNK),
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.JUNK,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 7. RemoteUnread appears when all higher-priority conditions are absent.
        assertEquals(
            MailboxBannerState.RemoteUnread(5),
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = null,
                hasEmptyableMailboxContent = false,
                scopedUnfetchedUnread = 5,
            ),
        )

        // 8. None when no banner condition is active.
        assertEquals(
            MailboxBannerState.None,
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = "   ",
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.INBOX,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 0,
            ),
        )
    }

    @Test
    fun resolveMailboxBannerStateGuardsInlineErrorEmptyMailboxAndRemoteUnreadConditions() {
        // InlineError is not shown as a banner when the list has no visible threads (full-screen ErrorState handles it).
        assertEquals(
            MailboxBannerState.None,
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = R.string.inbox_error_sync_failed,
                hasVisibleThreads = false,
                isLoading = false,
                isFilterActive = false,
                emptyableMailboxRole = null,
                hasEmptyableMailboxContent = false,
                scopedUnfetchedUnread = 0,
            ),
        )

        // EmptyMailboxAction and RemoteUnread are suppressed while loading or filtered.
        assertEquals(
            MailboxBannerState.None,
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = false,
                isFilterActive = true,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 3,
            ),
        )
        assertEquals(
            MailboxBannerState.None,
            resolveMailboxBannerState(
                syncBannerState = InboxSyncBannerState.None,
                failedSendCount = 0,
                inlineErrorMessage = null,
                inlineErrorMessageRes = null,
                hasVisibleThreads = true,
                isLoading = true,
                isFilterActive = false,
                emptyableMailboxRole = MailboxRole.TRASH,
                hasEmptyableMailboxContent = true,
                scopedUnfetchedUnread = 3,
            ),
        )
    }

    @Test
    fun resolveMailboxEmptyStateReturnsDistinctIconsAndStringsForEveryRoleAndCustomFolder() {
        val rolesAndNull: List<MailboxRole?> = MailboxRole.entries + listOf(null)
        val specs =
            rolesAndNull.map { role ->
                resolveMailboxEmptyState(
                    scope = ThreadScope.Mailbox("mb-${role?.name ?: "custom"}"),
                    mailboxRole = role,
                    mailboxName = if (role == null) "Receipts" else null,
                )
            }

        assertEquals(rolesAndNull.size, specs.map { it.icon }.toSet().size)
        assertEquals(rolesAndNull.size, specs.map { it.titleRes }.toSet().size)
        assertEquals(rolesAndNull.size, specs.map { it.subtitleRes }.toSet().size)

        rolesAndNull.zip(specs).forEach { (role, spec) ->
            assertEquals(mailboxIconFor(role), spec.icon)
        }

        val customNamed =
            resolveMailboxEmptyState(
                scope = ThreadScope.Mailbox("mb-custom"),
                mailboxRole = null,
                mailboxName = "  Receipts  ",
            )
        assertEquals(R.string.mailbox_empty_custom_title, customNamed.titleRes)
        assertEquals(R.string.mailbox_empty_custom_subtitle, customNamed.subtitleRes)
        assertEquals("Receipts", customNamed.folderDisplayName)

        val customFallback =
            resolveMailboxEmptyState(
                scope = ThreadScope.Mailbox("mb-custom-blank"),
                mailboxRole = null,
                mailboxName = "   ",
            )
        assertEquals(mailboxIconFor(null), customFallback.icon)
        assertEquals(R.string.mailbox_empty_custom_fallback_title, customFallback.titleRes)
        assertEquals(R.string.mailbox_empty_custom_fallback_subtitle, customFallback.subtitleRes)
        assertNull(customFallback.folderDisplayName)

        val unified = resolveMailboxEmptyState(scope = ThreadScope.Unified, mailboxRole = null)
        assertEquals(mailboxIconFor(MailboxRole.INBOX), unified.icon)
        assertEquals(R.string.inbox_empty_title, unified.titleRes)
        assertEquals(R.string.inbox_empty_subtitle, unified.subtitleRes)

        val snoozed = resolveMailboxEmptyState(scope = ThreadScope.Snoozed, mailboxRole = null)
        assertEquals(Icons.Outlined.Schedule, snoozed.icon)
        assertEquals(R.string.snoozed_empty_title, snoozed.titleRes)
        assertEquals(R.string.snoozed_empty_subtitle, snoozed.subtitleRes)

        val starred = resolveMailboxEmptyState(scope = ThreadScope.UnifiedStarred, mailboxRole = null)
        assertEquals(mailboxIconFor(MailboxRole.FLAGGED), starred.icon)
        assertEquals(R.string.mailbox_empty_flagged_title, starred.titleRes)
        assertEquals(R.string.mailbox_empty_flagged_subtitle, starred.subtitleRes)

        val sent = resolveMailboxEmptyState(scope = ThreadScope.UnifiedSent, mailboxRole = null)
        assertEquals(mailboxIconFor(MailboxRole.SENT), sent.icon)
        assertEquals(R.string.mailbox_empty_sent_title, sent.titleRes)
        assertEquals(R.string.mailbox_empty_sent_subtitle, sent.subtitleRes)

        val drafts = resolveMailboxEmptyState(scope = ThreadScope.UnifiedDrafts, mailboxRole = null)
        assertEquals(mailboxIconFor(MailboxRole.DRAFTS), drafts.icon)
        assertEquals(R.string.mailbox_empty_drafts_title, drafts.titleRes)
        assertEquals(R.string.mailbox_empty_drafts_subtitle, drafts.subtitleRes)

        val allMail = resolveMailboxEmptyState(scope = ThreadScope.UnifiedAllMail, mailboxRole = null)
        assertEquals(mailboxIconFor(MailboxRole.ALL), allMail.icon)
        assertEquals(R.string.mailbox_empty_all_title, allMail.titleRes)
        assertEquals(R.string.mailbox_empty_all_subtitle, allMail.subtitleRes)
    }
}
