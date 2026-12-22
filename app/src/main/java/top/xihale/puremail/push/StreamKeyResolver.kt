package top.xihale.puremail.push

import top.xihale.puremail.core.NewMessage
import top.xihale.puremail.core.SendingSignals
import java.util.Locale

/**
 * Pure-JVM, strictly vendor-agnostic stream key derivation from standard email signals.
 *
 * Resolution order:
 * 1. RFC `List-Id` or `Mailing-List` header when present.
 * 2. Normalized sender address/domain combined with [top.xihale.puremail.core.Category]
 *    and [SendingSignals], plus optional generic subject template stem.
 *
 * Applies zero vendor-specific branches or hardcoded domain allowlists.
 */
object StreamKeyResolver {

    private val ANGLE_BRACKET_REGEX = Regex("""<([^>]+)>""")
    private val SUBJECT_PREFIX_REGEX = Regex("""^(?:(?:re|fwd?|aw|sv|回复|转发)\s*[:：]\s*)+""", RegexOption.IGNORE_CASE)
    private val BRACKET_TAG_REGEX = Regex("""\[[^\]]*]""")
    private val VARIABLE_TOKEN_REGEX = Regex("""(?:#?\d+|0x[0-9a-f]+|[0-9a-f]{8,})""", RegexOption.IGNORE_CASE)
    private val NON_WORD_REGEX = Regex("""[^\p{L}\s]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val LOCAL_PART_DYNAMIC_SUFFIX = Regex("""[-_.]?(?:[0-9a-f]{6,}|\d{3,})$""", RegexOption.IGNORE_CASE)

    private val GENERIC_SENDING_SUBDOMAINS = setOf(
        "mail",
        "email",
        "emails",
        "e",
        "em",
        "m",
        "mailing",
        "mailer",
        "mg",
        "send",
        "notify",
        "notification",
        "notifications",
        "notice",
        "notices",
        "alert",
        "alerts",
        "reply",
        "bounce",
        "bounces",
        "mta",
        "service",
        "services",
        "account",
        "accounts",
    )

    fun resolve(
        message: NewMessage,
        includeSubjectStem: Boolean = false,
    ): String {
        normalizeListId(message.listId)?.let { listKey ->
            return "list:$listKey"
        }

        val rawSender = message.email.originalSender
            ?.takeIf { it.isNotBlank() }
            ?: message.email.from.firstOrNull()?.email
                ?.takeIf { it.isNotBlank() }

        val categoryTag = message.category.name.lowercase(Locale.ROOT)
        val signalTag = signalFlagsTag(message.signals)

        val normalizedSender = rawSender?.let(::normalizeSenderAddress)
        val stem = if (includeSubjectStem || normalizedSender == null) {
            normalizeSubjectStem(message.email.subject)
        } else {
            null
        }

        return buildString {
            if (normalizedSender != null) {
                append("sender:")
                append(normalizedSender)
            } else {
                append("sender:unknown")
            }
            append('|')
            append(categoryTag)
            append('|')
            append(signalTag)
            if (!stem.isNullOrEmpty()) {
                append("|stem:")
                append(stem)
            }
        }
    }

    fun normalizeListId(rawListId: String?): String? {
        val trimmed = rawListId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val extracted = ANGLE_BRACKET_REGEX.find(trimmed)?.groupValues?.getOrNull(1) ?: trimmed
        val normalized = extracted
            .trim()
            .lowercase(Locale.ROOT)
            .replace(WHITESPACE_REGEX, "-")
            .trim('-', '.')
        return normalized.takeIf { it.isNotEmpty() }
    }

    fun normalizeSenderAddress(rawEmail: String): String? {
        val trimmed = rawEmail.trim().lowercase(Locale.ROOT)
        val atIdx = trimmed.lastIndexOf('@')
        if (atIdx <= 0 || atIdx >= trimmed.lastIndex) return null

        val rawLocal = trimmed.substring(0, atIdx)
        val rawDomain = trimmed.substring(atIdx + 1).trim('.')
        if (rawDomain.isEmpty()) return null

        // Strip plus-addressing tags (RFC 5233 subaddressing) and VERP-like numeric/hex suffixes.
        val withoutPlus = rawLocal.substringBefore('+')
        val normalizedLocal = withoutPlus
            .replace(LOCAL_PART_DYNAMIC_SUFFIX, "")
            .ifBlank { withoutPlus }

        val normalizedDomain = normalizeDomain(rawDomain)
        return "$normalizedLocal@$normalizedDomain"
    }

    fun normalizeDomain(domain: String): String {
        val parts = domain.lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        var start = 0
        while (parts.size - start > 2 && parts[start] in GENERIC_SENDING_SUBDOMAINS) {
            start++
        }
        return parts.subList(start, parts.size).joinToString(".")
    }

    fun normalizeSubjectStem(subject: String?): String? {
        val raw = subject?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleaned = raw
            .replace(SUBJECT_PREFIX_REGEX, "")
            .replace(BRACKET_TAG_REGEX, " ")
            .replace(VARIABLE_TOKEN_REGEX, " ")
            .replace(NON_WORD_REGEX, " ")
            .lowercase(Locale.ROOT)
            .trim()
        if (cleaned.isEmpty()) return null
        val tokens = cleaned.split(WHITESPACE_REGEX).filter { it.length >= 2 }.take(4)
        return tokens.joinToString("-").takeIf { it.isNotEmpty() }
    }

    private fun signalFlagsTag(signals: SendingSignals): String {
        val parts = mutableListOf<String>()
        if (signals.automated) parts.add("auto")
        if (signals.bulk) parts.add("bulk")
        if (signals.marketing) parts.add("mkt")
        if (signals.oneClick) parts.add("1click")
        return if (parts.isEmpty()) "direct" else parts.joinToString("+")
    }
}
