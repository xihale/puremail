package top.xihale.puremail.feature.search

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope

@Immutable
@Serializable
sealed interface SearchScope {
    @Serializable
    data object AllMail : SearchScope

    @Serializable
    data class SingleMailbox(
        val mailboxId: String,
    ) : SearchScope

    @Serializable
    data class UnifiedRole(
        val role: MailboxRole,
    ) : SearchScope

    @Serializable
    data object UnifiedStarred : SearchScope
}

fun ThreadScope.toSearchScope(): SearchScope =
    when (this) {
        is ThreadScope.Mailbox -> SearchScope.SingleMailbox(mailboxId)

        is ThreadScope.UnifiedSent -> SearchScope.UnifiedRole(MailboxRole.SENT)

        is ThreadScope.UnifiedDrafts -> SearchScope.UnifiedRole(MailboxRole.DRAFTS)

        is ThreadScope.UnifiedStarred -> SearchScope.UnifiedStarred

        is ThreadScope.Unified,
        is ThreadScope.UnifiedAllMail,
        is ThreadScope.Snoozed,
        is ThreadScope.Muted,
        -> SearchScope.AllMail
    }
