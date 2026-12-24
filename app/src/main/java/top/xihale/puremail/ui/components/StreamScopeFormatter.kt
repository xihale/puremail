package top.xihale.puremail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.StreamScopeKind
import java.util.Locale

sealed interface FormattedScopeValue {
    data class CategoryLabel(
        val category: Category,
    ) : FormattedScopeValue

    data class MailingList(
        val listId: String,
    ) : FormattedScopeValue

    data class SenderTopic(
        val sender: String,
        val topic: String,
    ) : FormattedScopeValue

    data object UnknownSender : FormattedScopeValue

    data class Plain(
        val text: String,
    ) : FormattedScopeValue
}

object StreamScopeFormatter {
    private const val PREFIX_STREAM = "stream:"
    private const val PREFIX_LIST = "list:"
    private const val PREFIX_SENDER = "sender:"
    private const val UNKNOWN_SENDER = "unknown"

    fun parse(
        scopeKind: StreamScopeKind,
        scopeValue: String,
    ): FormattedScopeValue {
        val trimmed = scopeValue.trim()
        if (trimmed.isEmpty()) {
            return FormattedScopeValue.Plain("")
        }
        return when (scopeKind) {
            StreamScopeKind.CATEGORY -> {
                parseCategory(trimmed)
                    ?.let { FormattedScopeValue.CategoryLabel(it) }
                    ?: FormattedScopeValue.Plain(trimmed)
            }

            StreamScopeKind.STREAM -> {
                parseStreamValue(trimmed)
            }

            StreamScopeKind.SENDER, StreamScopeKind.DOMAIN -> {
                FormattedScopeValue.Plain(trimmed)
            }
        }
    }

    fun parseCategory(raw: String?): Category? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "primary" -> Category.PRIMARY
            "transactions" -> Category.TRANSACTIONS
            "updates" -> Category.UPDATES
            "promotions" -> Category.PROMOTIONS
            else -> null
        }

    fun parseCategoryFromStreamKey(streamKey: String?): Category? {
        val trimmed = streamKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!trimmed.startsWith(PREFIX_SENDER, ignoreCase = true)) return null
        val parts = trimmed.split('|')
        if (parts.size < 2) return null
        return parseCategory(parts[1])
    }

    private fun parseStreamValue(trimmed: String): FormattedScopeValue {
        return when {
            trimmed.startsWith(PREFIX_STREAM, ignoreCase = true) -> {
                val remainder = trimmed.substring(PREFIX_STREAM.length).trim()
                FormattedScopeValue.Plain(remainder.ifEmpty { trimmed })
            }

            trimmed.startsWith(PREFIX_LIST, ignoreCase = true) -> {
                val listId = trimmed.substring(PREFIX_LIST.length).trim()
                if (listId.isNotEmpty()) {
                    FormattedScopeValue.MailingList(listId)
                } else {
                    FormattedScopeValue.Plain(trimmed)
                }
            }

            trimmed.startsWith(PREFIX_SENDER, ignoreCase = true) -> {
                val rest = trimmed.substring(PREFIX_SENDER.length)
                val base = rest.substringBefore('|').trim()
                if (base.isEmpty()) {
                    return FormattedScopeValue.Plain(trimmed)
                }
                if (base.equals(UNKNOWN_SENDER, ignoreCase = true)) {
                    return FormattedScopeValue.UnknownSender
                }
                val hashIndex = base.indexOf('#')
                if (hashIndex >= 0) {
                    val sender = base.substring(0, hashIndex).trim()
                    val topic = base.substring(hashIndex + 1).trim()
                    when {
                        sender.isEmpty() -> FormattedScopeValue.Plain(trimmed)
                        sender.equals(UNKNOWN_SENDER, ignoreCase = true) -> FormattedScopeValue.UnknownSender
                        topic.isNotEmpty() -> FormattedScopeValue.SenderTopic(sender = sender, topic = topic)
                        else -> FormattedScopeValue.Plain(sender)
                    }
                } else {
                    FormattedScopeValue.Plain(base)
                }
            }

            else -> {
                FormattedScopeValue.Plain(trimmed)
            }
        }
    }
}

@Composable
fun formatStreamScopeValue(
    scopeKind: StreamScopeKind,
    scopeValue: String,
): String = StreamScopeFormatter.parse(scopeKind, scopeValue).asDisplayString()

@Composable
fun FormattedScopeValue.asDisplayString(): String =
    when (this) {
        is FormattedScopeValue.CategoryLabel -> category.displayLabel()
        is FormattedScopeValue.MailingList -> stringResource(R.string.cadence_scope_value_list, listId)
        is FormattedScopeValue.SenderTopic -> stringResource(R.string.cadence_scope_value_sender_topic, sender, topic)
        FormattedScopeValue.UnknownSender -> stringResource(R.string.cadence_scope_unknown_sender)
        is FormattedScopeValue.Plain -> text
    }
