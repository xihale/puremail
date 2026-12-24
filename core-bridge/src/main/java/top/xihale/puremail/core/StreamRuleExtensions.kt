package top.xihale.puremail.core

import java.util.Locale

private fun String?.normalizeScopeValue(): String? = this?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

private fun String?.normalizeAccountId(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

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
 * Resolves the list of [StreamScopeKind.STREAM] keys whose effective delivery mode is
 * [DeliveryMode.INSTANT].
 *
 * When [accountId] is `null` or blank, returns distinct trimmed `INSTANT` stream keys across all
 * `STREAM` rules. When [accountId] is non-blank, applies the same normalization and
 * account-over-global precedence as [resolveEffectiveRule].
 */
fun List<StreamRule>.resolveInstantStreamKeys(accountId: String? = null): List<String> {
    val normalizedAccountId = accountId.normalizeAccountId()
    if (normalizedAccountId == null) {
        return asSequence()
            .filter { it.scopeKind == StreamScopeKind.STREAM && it.deliveryMode == DeliveryMode.INSTANT }
            .map { it.scopeValue.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    val globalModes = LinkedHashMap<String, DeliveryMode>()
    val accountModes = LinkedHashMap<String, DeliveryMode>()
    val keyOrder = LinkedHashSet<String>()
    for (rule in this) {
        if (rule.scopeKind != StreamScopeKind.STREAM) continue
        val key = rule.scopeValue.normalizeScopeValue() ?: continue
        val ruleAccountId = rule.accountId.normalizeAccountId()
        when {
            ruleAccountId == normalizedAccountId -> {
                keyOrder.add(key)
                if (key !in accountModes) {
                    accountModes[key] = rule.deliveryMode
                }
            }

            ruleAccountId == null -> {
                keyOrder.add(key)
                globalModes[key] = rule.deliveryMode
            }
        }
    }
    return keyOrder.filter { key ->
        val effectiveMode = accountModes[key] ?: globalModes[key]
        effectiveMode == DeliveryMode.INSTANT
    }
}
