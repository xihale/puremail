package top.xihale.puremail.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import top.xihale.puremail.R
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.feature.mailboxes.mailboxIconFor
import top.xihale.puremail.ui.icons.NotificationsOff
import top.xihale.puremail.ui.icons.Schedule

@Immutable
sealed interface MailboxBannerState {
    data object None : MailboxBannerState

    data class AuthRequired(
        val accountId: String,
    ) : MailboxBannerState

    data class FailedSend(
        val count: Int,
    ) : MailboxBannerState

    data class SyncError(
        val accountId: String,
        @param:StringRes val messageRes: Int,
    ) : MailboxBannerState

    data class InlineError(
        val message: String? = null,
        @param:StringRes val messageRes: Int? = null,
    ) : MailboxBannerState

    data object Offline : MailboxBannerState

    data class EmptyMailboxAction(
        val role: MailboxRole,
    ) : MailboxBannerState

    data class RemoteUnread(
        val count: Int,
    ) : MailboxBannerState
}

/**
 * Pure priority resolver that selects at most one active banner for the mailbox header slot
 * in strict order:
 * 1. [MailboxBannerState.AuthRequired]
 * 2. [MailboxBannerState.FailedSend]
 * 3. [MailboxBannerState.SyncError]
 * 4. [MailboxBannerState.InlineError] (suppressed whenever AuthRequired or SyncError is active)
 * 5. [MailboxBannerState.Offline]
 * 6. [MailboxBannerState.EmptyMailboxAction]
 * 7. [MailboxBannerState.RemoteUnread]
 */
internal fun resolveMailboxBannerState(
    syncBannerState: InboxSyncBannerState,
    failedSendCount: Int,
    inlineErrorMessage: String?,
    @StringRes inlineErrorMessageRes: Int?,
    hasVisibleThreads: Boolean,
    isLoading: Boolean,
    isFilterActive: Boolean,
    emptyableMailboxRole: MailboxRole?,
    hasEmptyableMailboxContent: Boolean,
    scopedUnfetchedUnread: Int,
): MailboxBannerState {
    if (syncBannerState is InboxSyncBannerState.AuthRequired) {
        return MailboxBannerState.AuthRequired(accountId = syncBannerState.accountId)
    }
    if (failedSendCount > 0) {
        return MailboxBannerState.FailedSend(count = failedSendCount)
    }
    if (syncBannerState is InboxSyncBannerState.SyncError) {
        return MailboxBannerState.SyncError(
            accountId = syncBannerState.accountId,
            messageRes = syncBannerState.messageRes,
        )
    }
    val normalizedErrorMessage = inlineErrorMessage?.takeIf { it.isNotBlank() }
    if (hasVisibleThreads && (normalizedErrorMessage != null || inlineErrorMessageRes != null)) {
        return MailboxBannerState.InlineError(
            message = normalizedErrorMessage,
            messageRes = inlineErrorMessageRes,
        )
    }
    if (syncBannerState is InboxSyncBannerState.Offline) {
        return MailboxBannerState.Offline
    }
    val validEmptyableRole =
        emptyableMailboxRole?.takeIf { it == MailboxRole.TRASH || it == MailboxRole.JUNK }
    if (validEmptyableRole != null && !isLoading && !isFilterActive && hasEmptyableMailboxContent) {
        return MailboxBannerState.EmptyMailboxAction(role = validEmptyableRole)
    }
    if (!isLoading && !isFilterActive && hasVisibleThreads && scopedUnfetchedUnread > 0) {
        return MailboxBannerState.RemoteUnread(count = scopedUnfetchedUnread)
    }
    return MailboxBannerState.None
}

@Immutable
data class MailboxEmptyStateSpec(
    val icon: ImageVector,
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
    val folderDisplayName: String? = null,
)

/**
 * Pure resolver mapping [ThreadScope] and [MailboxRole] to a role-specific icon from
 * [mailboxIconFor] and dedicated localized title/subtitle string resources.
 */
internal fun resolveMailboxEmptyState(
    scope: ThreadScope,
    mailboxRole: MailboxRole?,
    mailboxName: String? = null,
): MailboxEmptyStateSpec =
    when (scope) {
        is ThreadScope.Unified -> {
            MailboxEmptyStateSpec(
                icon = mailboxIconFor(MailboxRole.INBOX),
                titleRes = R.string.inbox_empty_title,
                subtitleRes = R.string.inbox_empty_subtitle,
            )
        }

        is ThreadScope.UnifiedStarred -> {
            MailboxEmptyStateSpec(
                icon = mailboxIconFor(MailboxRole.FLAGGED),
                titleRes = R.string.mailbox_empty_flagged_title,
                subtitleRes = R.string.mailbox_empty_flagged_subtitle,
            )
        }

        is ThreadScope.UnifiedSent -> {
            MailboxEmptyStateSpec(
                icon = mailboxIconFor(MailboxRole.SENT),
                titleRes = R.string.mailbox_empty_sent_title,
                subtitleRes = R.string.mailbox_empty_sent_subtitle,
            )
        }

        is ThreadScope.UnifiedDrafts -> {
            MailboxEmptyStateSpec(
                icon = mailboxIconFor(MailboxRole.DRAFTS),
                titleRes = R.string.mailbox_empty_drafts_title,
                subtitleRes = R.string.mailbox_empty_drafts_subtitle,
            )
        }

        is ThreadScope.UnifiedAllMail -> {
            MailboxEmptyStateSpec(
                icon = mailboxIconFor(MailboxRole.ALL),
                titleRes = R.string.mailbox_empty_all_title,
                subtitleRes = R.string.mailbox_empty_all_subtitle,
            )
        }

        is ThreadScope.Snoozed -> {
            MailboxEmptyStateSpec(
                icon = Icons.Outlined.Schedule,
                titleRes = R.string.snoozed_empty_title,
                subtitleRes = R.string.snoozed_empty_subtitle,
            )
        }

        is ThreadScope.Muted -> {
            MailboxEmptyStateSpec(
                icon = Icons.Rounded.NotificationsOff,
                titleRes = R.string.muted_empty_title,
                subtitleRes = R.string.muted_empty_subtitle,
            )
        }

        is ThreadScope.Mailbox -> {
            val icon = mailboxIconFor(mailboxRole)
            when (mailboxRole) {
                MailboxRole.INBOX -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.inbox_empty_title,
                        subtitleRes = R.string.inbox_empty_subtitle,
                    )
                }

                MailboxRole.TRASH -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_trash_title,
                        subtitleRes = R.string.mailbox_empty_trash_subtitle,
                    )
                }

                MailboxRole.JUNK -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_junk_title,
                        subtitleRes = R.string.mailbox_empty_junk_subtitle,
                    )
                }

                MailboxRole.DRAFTS -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_drafts_title,
                        subtitleRes = R.string.mailbox_empty_drafts_subtitle,
                    )
                }

                MailboxRole.SENT -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_sent_title,
                        subtitleRes = R.string.mailbox_empty_sent_subtitle,
                    )
                }

                MailboxRole.ARCHIVE -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_archive_title,
                        subtitleRes = R.string.mailbox_empty_archive_subtitle,
                    )
                }

                MailboxRole.FLAGGED -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_flagged_title,
                        subtitleRes = R.string.mailbox_empty_flagged_subtitle,
                    )
                }

                MailboxRole.ALL -> {
                    MailboxEmptyStateSpec(
                        icon = icon,
                        titleRes = R.string.mailbox_empty_all_title,
                        subtitleRes = R.string.mailbox_empty_all_subtitle,
                    )
                }

                null -> {
                    val normalizedName = mailboxName?.trim()?.takeIf { it.isNotEmpty() }
                    if (normalizedName != null) {
                        MailboxEmptyStateSpec(
                            icon = icon,
                            titleRes = R.string.mailbox_empty_custom_title,
                            subtitleRes = R.string.mailbox_empty_custom_subtitle,
                            folderDisplayName = normalizedName,
                        )
                    } else {
                        MailboxEmptyStateSpec(
                            icon = icon,
                            titleRes = R.string.mailbox_empty_custom_fallback_title,
                            subtitleRes = R.string.mailbox_empty_custom_fallback_subtitle,
                        )
                    }
                }
            }
        }
    }
