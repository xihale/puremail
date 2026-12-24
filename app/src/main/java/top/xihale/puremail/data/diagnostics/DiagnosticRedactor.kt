package top.xihale.puremail.data.diagnostics

import top.xihale.puremail.util.UserFacingErrorMapper

/**
 * Redacts credentials, tokens, API keys, email addresses, and message subjects
 * before diagnostic entries are persisted in the on-device ring buffer or exported.
 */
object DiagnosticRedactor {
    private val EMAIL_ADDRESS_REGEX =
        Regex("""(?i)\b[A-Z0-9._%+\-]+@[A-Z0-9.\-]+\.[A-Z]{2,}\b""")

    private val MESSAGE_SUBJECT_REGEX =
        Regex("""(?i)\b(subject)\b(\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^;\r\n]+)""")

    private val EXTRA_SENSITIVE_KEY_VALUE_REGEX =
        Regex(
            """(?i)\b(api[-_]?key|x-api-key|client[-_]?secret|passphrase|session[-_]?id|cookie|set-cookie|oauth[-_]?token)\b(\s*[:=]\s*)(?:"[^"]*"|'[^']*'|\S+)""",
        )

    private val BASIC_AUTH_REGEX =
        Regex("""(?i)\bbasic\s+[A-Za-z0-9._~+/=-]{4,}""")

    /**
     * Sanitizes a single diagnostic message by applying [UserFacingErrorMapper.sanitizeDiagnostic]
     * together with email address, message subject, and extended credential redaction.
     */
    fun sanitizeEntry(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val firstLine =
            raw
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: return null
        val preRedacted = redactExtraPatterns(firstLine)
        val sanitized = UserFacingErrorMapper.sanitizeDiagnostic(preRedacted) ?: return null
        return redactExtraPatterns(sanitized)
    }

    /**
     * Sanitizes a full multi-line export bundle line by line through [sanitizeEntry]
     * so no raw credentials, email addresses, or message subjects can ever be written to disk.
     */
    fun sanitizeExportBundle(rawBundle: String): String =
        rawBundle
            .lineSequence()
            .map { line ->
                if (line.isBlank()) {
                    ""
                } else {
                    sanitizeEntry(line).orEmpty()
                }
            }.joinToString(separator = "\n")

    private fun redactExtraPatterns(input: String): String {
        val withoutBasic = BASIC_AUTH_REGEX.replace(input, "Basic [redacted]")
        val withoutExtraKeys =
            EXTRA_SENSITIVE_KEY_VALUE_REGEX.replace(withoutBasic) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}[redacted]"
            }
        val withoutSubjects =
            MESSAGE_SUBJECT_REGEX.replace(withoutExtraKeys) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}[redacted-subject]"
            }
        return EMAIL_ADDRESS_REGEX.replace(withoutSubjects, "[redacted-email]")
    }
}
