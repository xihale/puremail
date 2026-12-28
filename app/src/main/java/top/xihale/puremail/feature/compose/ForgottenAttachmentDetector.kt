package top.xihale.puremail.feature.compose

private val URL_REGEX =
    Regex(
        """(?i)(?:https?://|ftp://|www\.|mailto:)\S+""",
    )

private val ENGLISH_NEGATION_REGEX =
    Regex(
        """(?i)\b(?:(?:no|without)\s+(?:(?:an?|any)\s+)?(?:attachments?|attached)|not\s+attached)\b""",
    )

private val CHINESE_NEGATION_REGEX =
    Regex(
        """(?:无|没有|不含|无需|不需要|不用|未附|未带)附件|(?:无|没有|未)(?:附上|附带|附有|随附|已附)""",
    )

private val ENGLISH_ATTACHMENT_CUE_REGEX =
    Regex(
        """(?i)\b(?:see\s+attached|find\s+attached|attached|attachments?|attaching|enclosed|enclosing)\b""",
    )

private val CHINESE_ATTACHMENT_CUE_REGEX =
    Regex(
        """附件|附上|附带|附有|见附|随附|已附""",
    )

/**
 * Pure bilingual detector for forgotten-attachment cues in user-authored [subject] and [body].
 *
 * Inline `>` quoted lines, URLs, and explicit negation phrases (`no attachment`, `without attachment`,
 * `无附件`, etc.) are ignored. Callers must pass only user-authored text and never [ComposeUiState.quotedText]
 * or [ComposeUiState.signature].
 */
fun hasForgottenAttachmentCue(
    subject: String,
    body: String,
): Boolean = containsForgottenAttachmentCue(subject) || containsForgottenAttachmentCue(body)

private fun containsForgottenAttachmentCue(text: String): Boolean {
    if (text.isBlank()) return false
    return text.lineSequence().any { rawLine ->
        val trimmedStart = rawLine.trimStart()
        if (trimmedStart.isEmpty() || trimmedStart.startsWith(">")) {
            false
        } else {
            val sanitized =
                URL_REGEX
                    .replace(trimmedStart, " ")
                    .let { ENGLISH_NEGATION_REGEX.replace(it, " ") }
                    .let { CHINESE_NEGATION_REGEX.replace(it, " ") }
            ENGLISH_ATTACHMENT_CUE_REGEX.containsMatchIn(sanitized) ||
                CHINESE_ATTACHMENT_CUE_REGEX.containsMatchIn(sanitized)
        }
    }
}
