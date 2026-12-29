package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.data.DefaultReplyAction

class ThreadReplyActionTest {
    private val ownEmails = setOf("me@example.com")

    private fun sampleEmail(
        from: List<Address> = listOf(Address(name = "Alice", email = "alice@example.com")),
        to: List<Address> = listOf(Address(name = "Me", email = "me@example.com")),
        cc: List<Address> = emptyList(),
        replyTo: List<Address> = emptyList(),
    ): EmailSummary =
        EmailSummary(
            id = "email-1",
            accountId = "acc-1",
            threadId = "thread-1",
            subject = "Project update",
            from = from,
            to = to,
            cc = cc,
            replyTo = replyTo,
            receivedAt = 1_700_000_000_000.0,
        )

    @Test
    fun `default REPLY always resolves to REPLY even on group threads`() {
        val groupEmail =
            sampleEmail(
                to =
                    listOf(
                        Address(name = "Me", email = "me@example.com"),
                        Address(name = "Bob", email = "bob@example.com"),
                    ),
                cc = listOf(Address(name = "Carol", email = "carol@example.com")),
            )

        assertEquals(
            DefaultReplyAction.REPLY,
            resolvePrimaryReplyAction(
                defaultReplyAction = DefaultReplyAction.REPLY,
                email = groupEmail,
                isOwnAccountEmail = { it in ownEmails },
            ),
        )
    }

    @Test
    fun `default REPLY_ALL falls back to REPLY on 1-to-1 emails with no extra recipients`() {
        val oneToOneEmail =
            sampleEmail(
                from = listOf(Address(name = "Alice", email = "alice@example.com")),
                to = listOf(Address(name = "Me", email = "ME@Example.com")),
                cc = emptyList(),
            )

        assertEquals(
            DefaultReplyAction.REPLY,
            resolvePrimaryReplyAction(
                defaultReplyAction = DefaultReplyAction.REPLY_ALL,
                email = oneToOneEmail,
                isOwnAccountEmail = { it in ownEmails },
            ),
        )
    }

    @Test
    fun `default REPLY_ALL falls back to REPLY when recipients only duplicate sender or replyTo`() {
        val duplicateRecipientsEmail =
            sampleEmail(
                from = listOf(Address(name = "Alice", email = "alice@example.com")),
                replyTo = listOf(Address(name = "Team", email = "team@example.com")),
                to =
                    listOf(
                        Address(name = "Team", email = " TEAM@example.com "),
                        Address(name = "Me", email = "me@example.com"),
                    ),
                cc = listOf(Address(name = "Blank", email = "   ")),
            )

        assertEquals(
            DefaultReplyAction.REPLY,
            resolvePrimaryReplyAction(
                defaultReplyAction = DefaultReplyAction.REPLY_ALL,
                email = duplicateRecipientsEmail,
                isOwnAccountEmail = { it in ownEmails },
            ),
        )
    }

    @Test
    fun `default REPLY_ALL resolves to REPLY_ALL when extra To recipient exists`() {
        val groupToEmail =
            sampleEmail(
                to =
                    listOf(
                        Address(name = "Me", email = "me@example.com"),
                        Address(name = "Bob", email = "bob@example.com"),
                    ),
            )

        assertEquals(
            DefaultReplyAction.REPLY_ALL,
            resolvePrimaryReplyAction(
                defaultReplyAction = DefaultReplyAction.REPLY_ALL,
                email = groupToEmail,
                isOwnAccountEmail = { it in ownEmails },
            ),
        )
    }

    @Test
    fun `default REPLY_ALL resolves to REPLY_ALL when extra Cc recipient exists`() {
        val groupCcEmail =
            sampleEmail(
                to = listOf(Address(name = "Me", email = "me@example.com")),
                cc = listOf(Address(name = "Carol", email = "carol@example.com")),
            )

        assertEquals(
            DefaultReplyAction.REPLY_ALL,
            resolvePrimaryReplyAction(
                defaultReplyAction = DefaultReplyAction.REPLY_ALL,
                email = groupCcEmail,
                isOwnAccountEmail = { it in ownEmails },
            ),
        )
    }
}
