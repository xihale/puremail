package top.xihale.puremail.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamRuleExtensionsTest {
    private fun rule(
        id: String,
        accountId: String?,
        scopeKind: StreamScopeKind = StreamScopeKind.STREAM,
        scopeValue: String = "stream:ci@example.org",
        deliveryMode: DeliveryMode = DeliveryMode.INSTANT,
        updatedAt: Double = 1.0,
    ) = StreamRule(
        id = id,
        accountId = accountId,
        scopeKind = scopeKind,
        scopeValue = scopeValue,
        deliveryMode = deliveryMode,
        updatedAt = updatedAt,
    )

    @Test
    fun resolveEffectiveRulePrefersExactAccountOverGlobal() {
        val globalRule = rule(id = "global", accountId = null, deliveryMode = DeliveryMode.SCHEDULED_DIGEST)
        val accountRule = rule(id = "acct", accountId = "acc-1", deliveryMode = DeliveryMode.SILENT_IN_INBOX)

        val resolved =
            listOf(globalRule, accountRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            )

        assertEquals(accountRule, resolved)
    }

    @Test
    fun resolveEffectiveRuleFallsBackToGlobalWhenAccountRuleMissing() {
        val globalRule = rule(id = "global", accountId = null, deliveryMode = DeliveryMode.SCHEDULED_DIGEST)
        val otherAccountRule = rule(id = "other", accountId = "acc-2", deliveryMode = DeliveryMode.SILENT_IN_INBOX)

        val resolved =
            listOf(otherAccountRule, globalRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            )

        assertEquals(globalRule, resolved)
    }

    @Test
    fun resolveEffectiveRuleExcludesOtherAccountRules() {
        val otherAccountRule = rule(id = "other", accountId = "acc-2", deliveryMode = DeliveryMode.SILENT_IN_INBOX)

        val resolved =
            listOf(otherAccountRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            )

        assertNull(resolved)
    }

    @Test
    fun resolveEffectiveRuleNormalizesWhitespaceAndCaseForScopeAndAccount() {
        val accountRule =
            rule(
                id = "acct",
                accountId = "  acc-1  ",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "  Alerts@Example.ORG ",
                deliveryMode = DeliveryMode.BURST_COALESCED,
            )

        val resolved =
            listOf(accountRule).resolveEffectiveRule(
                accountId = "\tacc-1\n",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = " alerts@example.org  ",
            )

        assertEquals(accountRule, resolved)
    }

    @Test
    fun resolveEffectiveRuleTreatsBlankAccountIdAsGlobal() {
        val globalRule = rule(id = "global", accountId = "   ", deliveryMode = DeliveryMode.SCHEDULED_DIGEST)
        val accountRule = rule(id = "acct", accountId = "acc-1", deliveryMode = DeliveryMode.SILENT_IN_INBOX)

        assertEquals(
            globalRule,
            listOf(accountRule, globalRule).resolveEffectiveRule(
                accountId = "   ",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            ),
        )
        assertEquals(
            globalRule,
            listOf(accountRule, globalRule).resolveEffectiveRule(
                accountId = null,
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            ),
        )
    }

    @Test
    fun resolveEffectiveRuleReturnsNullForNullOrBlankScopeValue() {
        val globalRule = rule(id = "global", accountId = null, scopeValue = "stream:ci@example.org")
        val blankRule = rule(id = "blank", accountId = null, scopeValue = "   ")

        assertNull(
            listOf(globalRule, blankRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = null,
            ),
        )
        assertNull(
            listOf(globalRule, blankRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "   ",
            ),
        )
    }

    @Test
    fun resolveEffectiveRuleSelectsLastMatchingGlobalRuleOnDuplicates() {
        val firstGlobal = rule(id = "g1", accountId = null, deliveryMode = DeliveryMode.INSTANT, updatedAt = 1.0)
        val secondGlobal = rule(id = "g2", accountId = null, deliveryMode = DeliveryMode.SILENT_IN_INBOX, updatedAt = 2.0)

        val resolved =
            listOf(firstGlobal, secondGlobal).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            )

        assertEquals(secondGlobal, resolved)
    }

    @Test
    fun resolveEffectiveRuleRespectsScopeKind() {
        val senderRule =
            rule(
                id = "sender",
                accountId = "acc-1",
                scopeKind = StreamScopeKind.SENDER,
                scopeValue = "stream:ci@example.org",
            )

        val resolved =
            listOf(senderRule).resolveEffectiveRule(
                accountId = "acc-1",
                scopeKind = StreamScopeKind.STREAM,
                scopeValue = "stream:ci@example.org",
            )

        assertNull(resolved)
    }
}
