package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("urgent-payouts@external-mail.net", summary.primaryAddress?.email)
        assertEquals(0, summary.additionalMismatchCount)
    }

    @Test
    fun replyToMismatch_suppressesSameDomainRoutineRouting() {
        val from = listOf(Address(name = "Acme Receipts", email = "noreply@acme-corp.com"))
        val replyTo = listOf(Address(name = "Acme Support", email = "support@acme-corp.com"))

        assertFalse(hasReplyToMismatch(from = from, replyTo = replyTo))
        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.SAME_DOMAIN, summary.level)
        assertEquals("support@acme-corp.com", summary.primaryAddress?.email)
        assertEquals(0, summary.additionalMismatchCount)
    }

    @Test
    fun replyToMismatch_ignoresCaseInsensitiveSameAddress() {
        val from = listOf(Address(email = "Billing@Acme-Corp.com"))
        val replyTo = listOf(Address(email = "billing@acme-corp.com"))

        assertFalse(hasReplyToMismatch(from = from, replyTo = replyTo))
        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.NONE, summary.level)
        assertNull(summary.primaryAddress)
        assertEquals(0, summary.additionalMismatchCount)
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
                to = replyTo,
            ),
        )
        assertEquals(
            ReplyToMismatchLevel.NONE,
            classifyReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
                to = replyTo,
            ),
        )
        assertFalse(
            hasReplyToMismatch(
                from = from,
                replyTo = replyTo,
                streamKey = "list:dev-list.lists.example.org",
                cc = replyTo,
            ),
        )
        assertEquals(
            ReplyToMismatchLevel.NONE,
            classifyReplyToMismatch(
                from = from,
                replyTo = replyTo,
                streamKey = "list:dev-list.lists.example.org",
                cc = replyTo,
            ),
        )
    }

    @Test
    fun replyToMismatch_suppressesMailingListWhenSignedByAlignsWithReplyToDomain() {
        val from = listOf(Address(email = "alice@example.org"))
        val replyTo = listOf(Address(email = "dev-list@lists.example.org"))
        val senderAuth =
            SenderAuth(
                spf = AuthStatus.PASS,
                dkim = AuthStatus.PASS,
                dmarc = AuthStatus.PASS,
                signedBy = "lists.example.org",
                verdict = AuthVerdict.VERIFIED,
            )

        assertFalse(
            hasReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
                to = listOf(Address(email = "subscriber@puremail.app")),
                senderAuth = senderAuth,
            ),
        )
        assertEquals(
            ReplyToMismatchLevel.NONE,
            classifyReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
                to = listOf(Address(email = "subscriber@puremail.app")),
                senderAuth = senderAuth,
            ),
        )
    }

    @Test
    fun replyToMismatch_flagsForgedListIdWithUnrelatedCrossDomainReplyTo() {
        val from = listOf(Address(name = "Billing", email = "billing@acme-corp.com"))
        val replyTo = listOf(Address(email = "urgent-payouts@external-mail.net"))
        val to = listOf(Address(email = "victim@puremail.app"))

        val summaryByListId =
            analyzeReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
                to = to,
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summaryByListId.level)
        assertEquals("urgent-payouts@external-mail.net", summaryByListId.primaryAddress?.email)

        val summaryByStreamKey =
            analyzeReplyToMismatch(
                from = from,
                replyTo = replyTo,
                streamKey = "list:dev-list.lists.example.org",
                to = to,
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summaryByStreamKey.level)
        assertEquals("urgent-payouts@external-mail.net", summaryByStreamKey.primaryAddress?.email)
    }

    @Test
    fun replyToMismatch_flagsForgedListIdMatchingReplyToWhenAbsentFromRecipientsAndUnsigned() {
        val from = listOf(Address(email = "billing@acme-corp.com"))
        val replyTo = listOf(Address(email = "attacker@evil-mail.net"))
        val to = listOf(Address(email = "victim@puremail.app"))

        val summary =
            analyzeReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "attacker.evil-mail.net",
                to = to,
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("attacker@evil-mail.net", summary.primaryAddress?.email)
    }

    @Test
    fun replyToMismatch_flagsMailingListWhenSenderAuthFailed() {
        val from = listOf(Address(email = "alice@example.org"))
        val replyTo = listOf(Address(email = "dev-list@lists.example.org"))
        val failedAuth =
            SenderAuth(
                spf = AuthStatus.FAIL,
                dkim = AuthStatus.NONE,
                dmarc = AuthStatus.FAIL,
                signedBy = "lists.example.org",
                verdict = AuthVerdict.FAILED,
            )

        val summary =
            analyzeReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "dev-list.lists.example.org",
                to = replyTo,
                senderAuth = failedAuth,
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("dev-list@lists.example.org", summary.primaryAddress?.email)
    }

    @Test
    fun replyToMismatch_multiAddressReplyToWithLegitimateListStillFlagsAttacker() {
        val from = listOf(Address(email = "alice@example.org"))
        val listAddress = Address(email = "dev-list@lists.example.org")
        val attackerAddress = Address(email = "urgent-payouts@external-mail.net")

        val summary =
            analyzeReplyToMismatch(
                from = from,
                replyTo = listOf(listAddress, attackerAddress),
                listId = "dev-list.lists.example.org",
                to = listOf(listAddress),
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("urgent-payouts@external-mail.net", summary.primaryAddress?.email)
        assertEquals(0, summary.additionalMismatchCount)
    }

    @Test
    fun replyToMismatch_doesNotTreatTwoLabelListIdTldAsMatchingDomain() {
        val from = listOf(Address(email = "billing@acme-corp.com"))
        val replyTo = listOf(Address(email = "attacker@other.net"))

        val summary =
            analyzeReplyToMismatch(
                from = from,
                replyTo = replyTo,
                listId = "evil.net",
                to = replyTo,
            )
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("attacker@other.net", summary.primaryAddress?.email)
    }

    @Test
    fun replyToMismatch_selectsExternalAddressWhenSenderIsListedFirst() {
        val from = listOf(Address(email = "billing@acme-corp.com"))
        val replyTo =
            listOf(
                Address(email = "billing@acme-corp.com"),
                Address(email = "urgent-payouts@external-mail.net"),
            )

        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("urgent-payouts@external-mail.net", summary.primaryAddress?.email)
        assertEquals(0, summary.additionalMismatchCount)
    }

    @Test
    fun replyToMismatch_prefersCrossDomainOverSameDomainAndReportsAdditionalCount() {
        val from = listOf(Address(email = "billing@acme-corp.com"))
        val replyTo =
            listOf(
                Address(email = "billing@acme-corp.com"),
                Address(email = "support@acme-corp.com"),
                Address(email = "urgent-payouts@external-mail.net"),
                Address(email = "audit@other-external.org"),
            )

        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.CROSS_DOMAIN, summary.level)
        assertEquals("urgent-payouts@external-mail.net", summary.primaryAddress?.email)
        assertEquals(2, summary.additionalMismatchCount)
    }

    @Test
    fun replyToMismatch_sameDomainMultiAddressCountsAdditionalMismatches() {
        val from = listOf(Address(email = "noreply@acme-corp.com"))
        val replyTo =
            listOf(
                Address(email = "support@acme-corp.com"),
                Address(email = "help@acme-corp.com"),
            )

        val summary = analyzeReplyToMismatch(from = from, replyTo = replyTo)
        assertEquals(ReplyToMismatchLevel.SAME_DOMAIN, summary.level)
        assertEquals("support@acme-corp.com", summary.primaryAddress?.email)
        assertEquals(1, summary.additionalMismatchCount)
    }

    @Test
    fun formatMismatchedReplyToTarget_appendsAdditionalCountOnlyWhenPositive() {
        val primary = Address(email = "urgent-payouts@external-mail.net")
        assertEquals(
            "urgent-payouts@external-mail.net",
            formatMismatchedReplyToTarget(primary, 0) { email, count -> "$email (+$count more)" },
        )
        assertEquals(
            "urgent-payouts@external-mail.net (+2 more)",
            formatMismatchedReplyToTarget(primary, 2) { email, count -> "$email (+$count more)" },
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
