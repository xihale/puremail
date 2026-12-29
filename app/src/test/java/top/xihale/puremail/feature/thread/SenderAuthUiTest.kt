package top.xihale.puremail.feature.thread

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.AuthStatus
import top.xihale.puremail.core.AuthVerdict
import top.xihale.puremail.core.SenderAuth

class SenderAuthUiTest {
    @Test
    fun replyToMismatch_flagsDifferentAddressOnNonListMessage() {
        val from = listOf(Address(name = "Billing", email = "billing@acme-corp.com"))
        val replyTo = listOf(Address(email = "urgent-payouts@external-mail.net"))

        assertTrue(hasReplyToMismatch(from = from, replyTo = replyTo))
    }

    @Test
    fun replyToMismatch_ignoresCaseInsensitiveSameAddress() {
        val from = listOf(Address(email = "Billing@Acme-Corp.com"))
        val replyTo = listOf(Address(email = "billing@acme-corp.com"))

        assertFalse(hasReplyToMismatch(from = from, replyTo = replyTo))
    }

    @Test
    fun replyToMismatch_suppressesMailingListsByListIdOrStreamKey() {
        val from = listOf(Address(email = "alice@example.org"))
        val replyTo = listOf(Address(email = "dev-list@lists.example.org"))

        assertFalse(
            hasReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
            ),
        )
        assertFalse(
            hasReplyToMismatch(
                from = from,
                replyTo = replyTo,
                streamKey = "list:dev-list.lists.example.org",
            ),
        )
    }

    @Test
    fun senderAuthFailure_flagsFailedVerdictOrFailedDmarcOrBothSpfAndDkimFail() {
        assertTrue(
            hasSenderAuthFailure(
                SenderAuth(
                    spf = AuthStatus.FAIL,
                    dkim = AuthStatus.NONE,
                    dmarc = AuthStatus.FAIL,
                    verdict = AuthVerdict.FAILED,
                ),
            ),
        )
        assertTrue(
            hasSenderAuthFailure(
                SenderAuth(
                    spf = AuthStatus.FAIL,
                    dkim = AuthStatus.FAIL,
                    dmarc = AuthStatus.NONE,
                    verdict = AuthVerdict.UNVERIFIED,
                ),
            ),
        )
    }

    @Test
    fun senderAuthFailure_treatsMissingOrNeutralUnverifiedAsNonFailure() {
        assertFalse(hasSenderAuthFailure(null))
        assertFalse(
            hasSenderAuthFailure(
                SenderAuth(
                    spf = AuthStatus.NONE,
                    dkim = AuthStatus.NONE,
                    dmarc = AuthStatus.NONE,
                    verdict = AuthVerdict.UNVERIFIED,
                ),
            ),
        )
        assertFalse(
            hasSenderAuthFailure(
                SenderAuth(
                    spf = AuthStatus.PASS,
                    dkim = AuthStatus.PASS,
                    dmarc = AuthStatus.PASS,
                    tls = true,
                    verdict = AuthVerdict.VERIFIED,
                ),
            ),
        )
    }
}
