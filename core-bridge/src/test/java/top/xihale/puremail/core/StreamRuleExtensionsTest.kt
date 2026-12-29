package top.xihale.puremail.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun streamRuleIndexMatchesLinearResolveEffectiveRuleAcrossAllEdgeCases() {
        val rules =
            listOf(
                rule(id = "blank-scope", accountId = null, scopeValue = "   ", deliveryMode = DeliveryMode.BLOCK),
                rule(id = "global-1", accountId = null, scopeValue = "  Stream:CI@Example.ORG ", deliveryMode = DeliveryMode.INSTANT),
                rule(id = "global-2", accountId = "   ", scopeValue = "stream:ci@example.org", deliveryMode = DeliveryMode.SILENT_IN_INBOX),
                rule(id = "acc1-first", accountId = " acc-1 ", scopeValue = "STREAM:CI@EXAMPLE.ORG", deliveryMode = DeliveryMode.SCHEDULED_DIGEST),
                rule(id = "acc1-second", accountId = "acc-1", scopeValue = "stream:ci@example.org", deliveryMode = DeliveryMode.BURST_COALESCED),
                rule(id = "acc2-only", accountId = "acc-2", scopeValue = "stream:only-acc2", deliveryMode = DeliveryMode.SILENT_IN_INBOX),
                rule(
                    id = "sender-global",
                    accountId = null,
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "Alerts@Example.ORG",
                    deliveryMode = DeliveryMode.INSTANT,
                ),
            )
        val index = StreamRuleIndex.from(rules)

        val queries =
            listOf(
                Triple("acc-1", StreamScopeKind.STREAM, "stream:ci@example.org"),
                Triple("  acc-1\t", StreamScopeKind.STREAM, "  STREAM:CI@example.org "),
                Triple("acc-2", StreamScopeKind.STREAM, "stream:ci@example.org"),
                Triple("acc-2", StreamScopeKind.STREAM, "stream:only-acc2"),
                Triple("acc-1", StreamScopeKind.STREAM, "stream:only-acc2"),
                Triple(null, StreamScopeKind.STREAM, "stream:ci@example.org"),
                Triple("   ", StreamScopeKind.STREAM, "stream:ci@example.org"),
                Triple("acc-1", StreamScopeKind.STREAM, null),
                Triple("acc-1", StreamScopeKind.STREAM, "   "),
                Triple("acc-1", StreamScopeKind.SENDER, "alerts@example.org"),
                Triple("acc-1", StreamScopeKind.DOMAIN, "alerts@example.org"),
            )

        for ((accountId, scopeKind, scopeValue) in queries) {
            assertEquals(
                "Mismatch for ($accountId, $scopeKind, $scopeValue)",
                rules.resolveEffectiveRule(accountId, scopeKind, scopeValue),
                index.resolveEffectiveRule(accountId, scopeKind, scopeValue),
            )
        }

        // Explicitly verify duplicate tie-breaking: first account-scoped rule, last global rule.
        assertEquals(
            "acc1-first",
            index.resolveEffectiveRule("acc-1", StreamScopeKind.STREAM, "stream:ci@example.org")?.id,
        )
        assertEquals(
            "global-2",
            index.resolveEffectiveRule("acc-3", StreamScopeKind.STREAM, "stream:ci@example.org")?.id,
        )
    }

    @Test
    fun streamRuleIndexHasActiveSenderBlockRespectsGlobalAndAccountScoping() {
        val rules =
            listOf(
                rule(
                    id = "blank-block",
                    accountId = null,
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "   ",
                    deliveryMode = DeliveryMode.BLOCK,
                ),
                rule(
                    id = "acc1-instant",
                    accountId = "acc-1",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "global-blocked@example.org",
                    deliveryMode = DeliveryMode.INSTANT,
                ),
                rule(
                    id = "global-block",
                    accountId = null,
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "  Global-Blocked@Example.ORG ",
                    deliveryMode = DeliveryMode.BLOCK,
                ),
                rule(
                    id = "acc1-block",
                    accountId = " acc-1 ",
                    scopeKind = StreamScopeKind.SENDER,
                    scopeValue = "acc1-blocked@example.org",
                    deliveryMode = DeliveryMode.BLOCK,
                ),
                rule(
                    id = "stream-block-ignored",
                    accountId = null,
                    scopeKind = StreamScopeKind.STREAM,
                    scopeValue = "not-a-sender@example.org",
                    deliveryMode = DeliveryMode.BLOCK,
                ),
            )
        val index = StreamRuleIndex.from(rules)

        // Global block wins even when an account-scoped non-block SENDER rule exists.
        assertTrue(index.hasActiveSenderBlock("acc-1", "global-blocked@example.org"))
        assertTrue(index.hasActiveSenderBlock("acc-2", "GLOBAL-BLOCKED@example.org"))
        assertTrue(index.hasActiveSenderBlock(null, "global-blocked@example.org"))

        // Account-scoped block applies only to the matching account.
        assertTrue(index.hasActiveSenderBlock("acc-1", "acc1-blocked@example.org"))
        assertFalse(index.hasActiveSenderBlock("acc-2", "acc1-blocked@example.org"))
        assertFalse(index.hasActiveSenderBlock(null, "acc1-blocked@example.org"))

        // Non-sender block and blank inputs do not match.
        assertFalse(index.hasActiveSenderBlock("acc-1", "not-a-sender@example.org"))
        assertFalse(index.hasActiveSenderBlock("acc-1", null))
        assertFalse(index.hasActiveSenderBlock("acc-1", "   "))
        assertFalse(StreamRuleIndex.from(emptyList()).hasActiveSenderBlock("acc-1", "global-blocked@example.org"))
    }
}
