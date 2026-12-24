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

    @Test
    fun resolveInstantStreamKeysWithNullOrBlankAccountReturnsDistinctTrimmedInstantKeysAcrossAllRules() {
        val rules =
            listOf(
                rule(id = "1", accountId = "acc-1", scopeValue = "  stream:ci-alerts  ", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "2", accountId = "acc-2", scopeValue = "stream:ci-alerts", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "3", accountId = null, scopeValue = "stream:other", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "4", accountId = "acc-1", scopeValue = "stream:digest", deliveryMode = DeliveryMode.SCHEDULED_DIGEST),
                rule(id = "5", accountId = "acc-1", scopeValue = "   ", deliveryMode = DeliveryMode.INSTANT),
                rule(
                    id = "6",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "alerts@example.com",
                    deliveryMode = DeliveryMode.INSTANT,
                ),
            )

        assertEquals(listOf("stream:ci-alerts", "stream:other"), rules.resolveInstantStreamKeys(accountId = null))
        assertEquals(listOf("stream:ci-alerts", "stream:other"), rules.resolveInstantStreamKeys(accountId = "   "))
    }

    @Test
    fun resolveInstantStreamKeysWithAccountAppliesNormalizationAndAccountOverGlobalPrecedence() {
        val rules =
            listOf(
                // Global INSTANT overridden to SILENT by acc-1 with different casing/whitespace
                rule(id = "1", accountId = null, scopeValue = "  Stream:Muted  ", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "2", accountId = " acc-1 ", scopeValue = "stream:muted", deliveryMode = DeliveryMode.SILENT_IN_INBOX),
                // Global DIGEST overridden to INSTANT by acc-1 with different casing/whitespace
                rule(id = "3", accountId = null, scopeValue = "stream:promoted", deliveryMode = DeliveryMode.SCHEDULED_DIGEST),
                rule(id = "4", accountId = "acc-1", scopeValue = "  STREAM:PROMOTED ", deliveryMode = DeliveryMode.INSTANT),
                // Duplicate global rules: last global wins (INSTANT -> SILENT)
                rule(id = "5", accountId = null, scopeValue = "stream:dup-off", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "6", accountId = null, scopeValue = "STREAM:DUP-OFF", deliveryMode = DeliveryMode.SILENT_IN_INBOX),
                // Duplicate global rules: last global wins (SILENT -> INSTANT)
                rule(id = "7", accountId = null, scopeValue = "stream:dup-on", deliveryMode = DeliveryMode.SILENT_IN_INBOX),
                rule(id = "8", accountId = null, scopeValue = " STREAM:DUP-ON ", deliveryMode = DeliveryMode.INSTANT),
                // Other account INSTANT rule must be excluded
                rule(id = "9", accountId = "acc-2", scopeValue = "stream:other-acct", deliveryMode = DeliveryMode.INSTANT),
                // Non-STREAM scope must be ignored
                rule(
                    id = "10",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "alerts@example.org",
                    deliveryMode = DeliveryMode.INSTANT,
                ),
            )

        assertEquals(
            listOf("stream:promoted", "stream:dup-on"),
            rules.resolveInstantStreamKeys(accountId = "  acc-1 "),
        )
    }
}
