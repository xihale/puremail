package top.xihale.puremail.feature.compose

/**
 * Pure utilities for parsing and substituting `{{placeholder}}` tokens in email templates.
 *
 * Unmatched braces (`{{foo`, `bar}}`, `{foo}`, `{{}}`) are preserved verbatim as literal text.
 */
object TemplatePlaceholders {
    private val TOKEN_REGEX = Regex("""\{\{\s*([\p{L}\p{M}\p{N}_.-]+)\s*\}\}""")

    /**
     * Extracts unique placeholder token names in order of first appearance across [texts].
     * Tokens whose inner content is blank are ignored and treated as literal text.
     */
    fun extract(vararg texts: String?): List<String> {
        val seen = LinkedHashSet<String>()
        for (text in texts) {
            if (text.isNullOrEmpty()) continue
            for (match in TOKEN_REGEX.findAll(text)) {
                val rawName = match.groupValues[1].trim()
                if (rawName.isNotEmpty()) {
                    seen.add(rawName)
                }
            }
        }
        return seen.toList()
    }

    /**
     * Substitutes `{{token}}` occurrences in [text] with corresponding non-blank entries in [values].
     *
     * When a token is absent from [values] or its value is blank, the original `{{token}}` literal
     * is preserved so the user can edit it later in the draft. Unmatched braces are untouched.
     */
    fun substitute(
        text: String,
        values: Map<String, String>,
    ): String {
        if (text.isEmpty() || !text.contains("{{")) return text
        return TOKEN_REGEX.replace(text) { match ->
            val key = match.groupValues[1].trim()
            if (key.isEmpty()) {
                match.value
            } else {
                val replacement = values[key]
                if (!replacement.isNullOrBlank()) {
                    replacement
                } else {
                    match.value
                }
            }
        }
    }

    /**
     * Converts a snake_case or kebab-case placeholder token into a readable form label
     * (e.g. `first_name` -> `First name`).
     */
    fun humanize(token: String): String {
        val cleaned =
            token
                .replace('_', ' ')
                .replace('-', ' ')
                .replace(Regex("""\s+"""), " ")
                .trim()
        if (cleaned.isEmpty()) return token
        return cleaned.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }
    }
}
