package top.xihale.puremail.feature.search

import androidx.compose.runtime.Immutable
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class SearchDatePreset {
    LAST_7_DAYS,
    LAST_30_DAYS,
    LAST_6_MONTHS,
    OLDER_THAN_30_DAYS,
}

@Immutable
data class ParsedSearchFilters(
    val from: String? = null,
    val to: String? = null,
    val hasAttachment: Boolean = false,
    val isUnread: Boolean = false,
    val isStarred: Boolean = false,
    val afterDate: String? = null,
    val beforeDate: String? = null,
    val freeTerms: List<String> = emptyList(),
) {
    val hasDateFilter: Boolean
        get() = !afterDate.isNullOrBlank() || !beforeDate.isNullOrBlank()
}

object SearchQueryHelper {
    private val ISO_DATE: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun parse(raw: String): ParsedSearchFilters {
        if (raw.isBlank()) return ParsedSearchFilters()
        var from: String? = null
        var to: String? = null
        var hasAttachment = false
        var isUnread = false
        var isStarred = false
        var afterDate: String? = null
        var beforeDate: String? = null
        val freeTerms = mutableListOf<String>()

        for (token in tokenize(raw)) {
            val colon = token.indexOf(':')
            if (colon > 0 && token.substring(0, colon).all { it.isLetter() }) {
                val key = token.substring(0, colon).lowercase()
                val value = token.substring(colon + 1).trim().removeSurrounding("\"")
                if (value.isNotEmpty()) {
                    when (key) {
                        "from" -> {
                            from = value
                            continue
                        }

                        "to" -> {
                            to = value
                            continue
                        }

                        "has" -> {
                            if (value.equals("attachment", true) || value.equals("attachments", true)) {
                                hasAttachment = true
                                continue
                            }
                        }

                        "is" -> {
                            if (value.equals("unread", true)) {
                                isUnread = true
                                continue
                            }
                            if (value.equals("starred", true) || value.equals("flagged", true)) {
                                isStarred = true
                                continue
                            }
                        }

                        "after" -> {
                            if (isValidDate(value)) {
                                afterDate = value
                                continue
                            }
                        }

                        "before" -> {
                            if (isValidDate(value)) {
                                beforeDate = value
                                continue
                            }
                        }
                    }
                }
            }
            val cleaned = token.removeSurrounding("\"").trim()
            if (cleaned.isNotEmpty()) {
                freeTerms += cleaned
            }
        }

        return ParsedSearchFilters(
            from = from,
            to = to,
            hasAttachment = hasAttachment,
            isUnread = isUnread,
            isStarred = isStarred,
            afterDate = afterDate,
            beforeDate = beforeDate,
            freeTerms = freeTerms.toList(),
        )
    }

    fun toggleHasAttachment(raw: String): String {
        val current = parse(raw)
        val tokens =
            removeOperators(tokenize(raw)) { key, value ->
                key == "has" && (value.equals("attachment", true) || value.equals("attachments", true))
            }.toMutableList()
        if (!current.hasAttachment) {
            tokens += "has:attachment"
        }
        return tokens.joinToString(" ")
    }

    fun toggleUnread(raw: String): String {
        val current = parse(raw)
        val tokens =
            removeOperators(tokenize(raw)) { key, value ->
                key == "is" && value.equals("unread", true)
            }.toMutableList()
        if (!current.isUnread) {
            tokens += "is:unread"
        }
        return tokens.joinToString(" ")
    }

    fun toggleStarred(raw: String): String {
        val current = parse(raw)
        val tokens =
            removeOperators(tokenize(raw)) { key, value ->
                key == "is" && (value.equals("starred", true) || value.equals("flagged", true))
            }.toMutableList()
        if (!current.isStarred) {
            tokens += "is:starred"
        }
        return tokens.joinToString(" ")
    }

    fun setFrom(
        raw: String,
        sender: String?,
    ): String {
        val tokens = removeOperators(tokenize(raw)) { key, _ -> key == "from" }.toMutableList()
        val cleaned = sender?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            val formatted = if (cleaned.any { it.isWhitespace() }) "\"$cleaned\"" else cleaned
            tokens += "from:$formatted"
        }
        return tokens.joinToString(" ")
    }

    fun setTo(
        raw: String,
        recipient: String?,
    ): String {
        val tokens = removeOperators(tokenize(raw)) { key, _ -> key == "to" }.toMutableList()
        val cleaned = recipient?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            val formatted = if (cleaned.any { it.isWhitespace() }) "\"$cleaned\"" else cleaned
            tokens += "to:$formatted"
        }
        return tokens.joinToString(" ")
    }

    fun setDateRange(
        raw: String,
        afterDate: LocalDate?,
        beforeDate: LocalDate?,
    ): String {
        val tokens =
            removeOperators(tokenize(raw)) { key, value ->
                (key == "after" || key == "before") && isValidDate(value)
            }.toMutableList()
        val (resolvedAfter, resolvedBefore) =
            if (afterDate != null && beforeDate != null && afterDate.isAfter(beforeDate)) {
                beforeDate to afterDate
            } else {
                afterDate to beforeDate
            }
        if (resolvedAfter != null) {
            tokens += "after:${resolvedAfter.format(ISO_DATE)}"
        }
        if (resolvedBefore != null) {
            tokens += "before:${resolvedBefore.format(ISO_DATE)}"
        }
        return tokens.joinToString(" ")
    }

    fun applyDatePreset(
        raw: String,
        preset: SearchDatePreset?,
        today: LocalDate = LocalDate.now(),
    ): String =
        when (preset) {
            SearchDatePreset.LAST_7_DAYS -> setDateRange(raw, afterDate = today.minusDays(7), beforeDate = null)
            SearchDatePreset.LAST_30_DAYS -> setDateRange(raw, afterDate = today.minusDays(30), beforeDate = null)
            SearchDatePreset.LAST_6_MONTHS -> setDateRange(raw, afterDate = today.minusMonths(6), beforeDate = null)
            SearchDatePreset.OLDER_THAN_30_DAYS -> setDateRange(raw, afterDate = null, beforeDate = today.minusDays(30))
            null -> setDateRange(raw, afterDate = null, beforeDate = null)
        }

    fun applyFilters(
        raw: String,
        from: String? = null,
        to: String? = null,
        hasAttachment: Boolean = false,
        isUnread: Boolean = false,
        isStarred: Boolean = false,
        afterDate: LocalDate? = null,
        beforeDate: LocalDate? = null,
    ): String {
        val tokens =
            removeOperators(tokenize(raw)) { key, value ->
                when (key) {
                    "from", "to" -> {
                        true
                    }

                    "has" -> {
                        value.equals("attachment", true) || value.equals("attachments", true)
                    }

                    "is" -> {
                        value.equals("unread", true) ||
                            value.equals("starred", true) ||
                            value.equals("flagged", true)
                    }

                    "after", "before" -> {
                        isValidDate(value)
                    }

                    else -> {
                        false
                    }
                }
            }.toMutableList()

        val cleanedFrom = from?.trim().orEmpty()
        if (cleanedFrom.isNotEmpty()) {
            val formatted = if (cleanedFrom.any { it.isWhitespace() }) "\"$cleanedFrom\"" else cleanedFrom
            tokens += "from:$formatted"
        }

        val cleanedTo = to?.trim().orEmpty()
        if (cleanedTo.isNotEmpty()) {
            val formatted = if (cleanedTo.any { it.isWhitespace() }) "\"$cleanedTo\"" else cleanedTo
            tokens += "to:$formatted"
        }

        if (hasAttachment) {
            tokens += "has:attachment"
        }
        if (isUnread) {
            tokens += "is:unread"
        }
        if (isStarred) {
            tokens += "is:starred"
        }

        val (resolvedAfter, resolvedBefore) =
            if (afterDate != null && beforeDate != null && afterDate.isAfter(beforeDate)) {
                beforeDate to afterDate
            } else {
                afterDate to beforeDate
            }
        if (resolvedAfter != null) {
            tokens += "after:${resolvedAfter.format(ISO_DATE)}"
        }
        if (resolvedBefore != null) {
            tokens += "before:${resolvedBefore.format(ISO_DATE)}"
        }

        return tokens.joinToString(" ")
    }

    fun parseIsoDate(value: String?): LocalDate? {
        if (value.isNullOrBlank()) return null
        val parts = value.trim().split('-', '/')
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        return runCatching { LocalDate.of(y, m, d) }.getOrNull()
    }

    fun matchDatePreset(
        afterDate: String?,
        beforeDate: String?,
        today: LocalDate = LocalDate.now(),
    ): SearchDatePreset? {
        val after = parseIsoDate(afterDate)
        val before = parseIsoDate(beforeDate)
        return when {
            after == today.minusDays(7) && before == null -> SearchDatePreset.LAST_7_DAYS
            after == today.minusDays(30) && before == null -> SearchDatePreset.LAST_30_DAYS
            after == today.minusMonths(6) && before == null -> SearchDatePreset.LAST_6_MONTHS
            after == null && before == today.minusDays(30) -> SearchDatePreset.OLDER_THAN_30_DAYS
            else -> null
        }
    }

    private fun removeOperators(
        tokens: List<String>,
        predicate: (key: String, value: String) -> Boolean,
    ): List<String> =
        tokens.filterNot { token ->
            val colon = token.indexOf(':')
            if (colon <= 0 || !token.substring(0, colon).all { it.isLetter() }) {
                false
            } else {
                val key = token.substring(0, colon).lowercase()
                val value = token.substring(colon + 1).trim().removeSurrounding("\"")
                predicate(key, value)
            }
        }

    private fun tokenize(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in raw) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }

                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens += current.toString()
                        current.clear()
                    }
                }

                else -> {
                    current.append(ch)
                }
            }
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    private fun isValidDate(value: String): Boolean {
        val parts = value.split('-', '/')
        if (parts.size != 3) return false
        val y = parts[0].toIntOrNull() ?: return false
        val m = parts[1].toIntOrNull() ?: return false
        val d = parts[2].toIntOrNull() ?: return false
        return runCatching { LocalDate.of(y, m, d) }.isSuccess
    }
}
