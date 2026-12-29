package top.xihale.puremail.core

import java.util.EnumMap
import java.util.Locale

private fun String?.normalizeScopeValue(): String? = this?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

private fun String?.normalizeAccountId(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Immutable per-batch lookup index over a list of [StreamRule]s.
 *
 * Built in a single O(R) pass so repeated [resolveEffectiveRule] and [hasActiveSenderBlock] queries
 * run in O(1) time without re-scanning or re-normalizing rule strings.
 *
 * Preserves exact [List.resolveEffectiveRule] tie-breaking semantics:
 * - Rules with blank `scopeValue` are ignored.
 * - Blank `accountId` values are treated as global (`null`).
 * - Account-scoped rules keep the **first** matching rule (`putIfAbsent`).
 * - Global rules keep the **last** matching rule (overwrite `put`).
 * - Active sender blocks (`scopeKind == StreamScopeKind.SENDER && deliveryMode == DeliveryMode.BLOCK`)
 *   are indexed separately by global and account-scoped sets so global blocks still take precedence
 *   even when an account-scoped non-block `SENDER` rule exists.
 */
class StreamRuleIndex private constructor(
    private val accountRules: Map<String, EnumMap<StreamScopeKind, Map<String, StreamRule>>>,
    private val globalRules: EnumMap<StreamScopeKind, Map<String, StreamRule>>,
    private val globalBlockedSenders: Set<String>,
    private val accountBlockedSenders: Map<String, Set<String>>,
) {
    /**
     * Resolves the effective [StreamRule] for ([accountId], [scopeKind], [scopeValue]) in O(1) time.
     */
    fun resolveEffectiveRule(
        accountId: String?,
        scopeKind: StreamScopeKind,
        scopeValue: String?,
    ): StreamRule? {
        val normalizedScope = scopeValue.normalizeScopeValue() ?: return null
        val normalizedAccountId = accountId.normalizeAccountId()
        if (normalizedAccountId != null) {
            accountRules[normalizedAccountId]?.get(scopeKind)?.get(normalizedScope)?.let { return it }
        }
        return globalRules[scopeKind]?.get(normalizedScope)
    }

    /**
     * Returns `true` if [normalizedSender] has an active [StreamScopeKind.SENDER]
     * [DeliveryMode.BLOCK] rule globally or scoped to [accountId], in O(1) time.
     */
    fun hasActiveSenderBlock(
        accountId: String?,
        normalizedSender: String?,
    ): Boolean {
        val sender = normalizedSender.normalizeScopeValue() ?: return false
        if (sender in globalBlockedSenders) return true
        val normalizedAccountId = accountId.normalizeAccountId() ?: return false
        return accountBlockedSenders[normalizedAccountId]?.contains(sender) == true
    }

    companion object {
        val EMPTY: StreamRuleIndex =
            StreamRuleIndex(
                accountRules = emptyMap(),
                globalRules = EnumMap(StreamScopeKind::class.java),
                globalBlockedSenders = emptySet(),
                accountBlockedSenders = emptyMap(),
            )

        fun from(rules: List<StreamRule>): StreamRuleIndex {
            if (rules.isEmpty()) return EMPTY

            val accountRules = HashMap<String, EnumMap<StreamScopeKind, HashMap<String, StreamRule>>>()
            val globalRules = EnumMap<StreamScopeKind, HashMap<String, StreamRule>>(StreamScopeKind::class.java)
            val globalBlockedSenders = HashSet<String>()
            val accountBlockedSenders = HashMap<String, HashSet<String>>()

            for (rule in rules) {
                val normalizedScope = rule.scopeValue.normalizeScopeValue() ?: continue
                val ruleAccountId = rule.accountId.normalizeAccountId()

                if (ruleAccountId != null) {
                    val perKind =
                        accountRules.getOrPut(ruleAccountId) {
                            EnumMap(StreamScopeKind::class.java)
                        }
                    val perScope = perKind.getOrPut(rule.scopeKind) { HashMap() }
                    perScope.putIfAbsent(normalizedScope, rule)
                } else {
                    val perScope = globalRules.getOrPut(rule.scopeKind) { HashMap() }
                    perScope[normalizedScope] = rule
                }

                if (rule.scopeKind == StreamScopeKind.SENDER && rule.deliveryMode == DeliveryMode.BLOCK) {
                    if (ruleAccountId != null) {
                        accountBlockedSenders.getOrPut(ruleAccountId) { HashSet() }.add(normalizedScope)
                    } else {
                        globalBlockedSenders.add(normalizedScope)
                    }
                }
            }

            @Suppress("UNCHECKED_CAST")
            return StreamRuleIndex(
                accountRules = accountRules as Map<String, EnumMap<StreamScopeKind, Map<String, StreamRule>>>,
                globalRules = globalRules as EnumMap<StreamScopeKind, Map<String, StreamRule>>,
                globalBlockedSenders = globalBlockedSenders,
                accountBlockedSenders = accountBlockedSenders,
            )
        }
    }
}

/**
 * Resolves the effective [StreamRule] for ([accountId], [scopeKind], [scopeValue]).
 *
 * Normalization:
 * - [scopeValue] and each rule's [StreamRule.scopeValue] are trimmed and lowercased.
 * - [accountId] and each rule's [StreamRule.accountId] are trimmed, with blank values treated as `null`.
 *
 * Precedence:
 * - An exact normalized [accountId] match takes precedence over a global rule (`accountId == null`).
 * - Rules scoped to other accounts are ignored.
 * - When multiple global rules match, the last matching global rule is selected.
 */
fun List<StreamRule>.resolveEffectiveRule(
    accountId: String?,
    scopeKind: StreamScopeKind,
    scopeValue: String?,
): StreamRule? {
    val normalizedScope = scopeValue.normalizeScopeValue() ?: return null
    val normalizedAccountId = accountId.normalizeAccountId()
    var globalMatch: StreamRule? = null
    for (rule in this) {
        if (rule.scopeKind != scopeKind) continue
        if (rule.scopeValue.normalizeScopeValue() != normalizedScope) continue
        val ruleAccountId = rule.accountId.normalizeAccountId()
        when {
            normalizedAccountId != null && ruleAccountId == normalizedAccountId -> return rule
            ruleAccountId == null -> globalMatch = rule
        }
    }
    return globalMatch
}

/**
 * Resolves account-scoped [InstantStreamRule] entries for [StreamScopeKind.STREAM] rules whose
 * effective delivery mode is [DeliveryMode.INSTANT].
 *
 * When [accountId] is non-null, global rules provide defaults and rules scoped to [accountId]
 * override them; the returned entries are attributed to [accountId]. When [accountId] is `null`,
 * each matching rule keeps its own account scope (or `null` for global rules).
 */
fun List<StreamRule>.resolveInstantStreamRules(accountId: String? = null): List<InstantStreamRule> {
    val streamRules = filter { it.scopeKind == StreamScopeKind.STREAM }
    if (accountId != null) {
        val effective = LinkedHashMap<String, DeliveryMode>()
        for (rule in streamRules) {
            if (rule.accountId == null) {
                val key = rule.scopeValue.trim()
                if (key.isNotEmpty()) effective[key] = rule.deliveryMode
            }
        }
        for (rule in streamRules) {
            if (rule.accountId == accountId) {
                val key = rule.scopeValue.trim()
                if (key.isNotEmpty()) effective[key] = rule.deliveryMode
            }
        }
        return effective
            .filterValues { it == DeliveryMode.INSTANT }
            .keys
            .map { key -> InstantStreamRule(accountId = accountId, streamKey = key) }
    }
    return streamRules
        .asSequence()
        .filter { it.deliveryMode == DeliveryMode.INSTANT }
        .mapNotNull { rule ->
            val key = rule.scopeValue.trim()
            if (key.isEmpty()) {
                null
            } else {
                InstantStreamRule(accountId = rule.accountId, streamKey = key)
            }
        }.distinct()
        .toList()
}
