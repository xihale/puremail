package top.xihale.puremail.push

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Zero-knowledge push wake-up payload sent by a self-hosted relay.
 *
 * Intentionally contains only routing metadata (`account_id`, `mailbox`, `uid`, `ts`) — never
 * email subjects, senders, or bodies — so the push transport never sees message contents.
 */
@Serializable
data class PushWakeupPayload(
    @SerialName("account_id")
    val accountId: String,
    val mailbox: String = "INBOX",
    val uid: Long? = null,
    val ts: Long? = null,
)

/**
 * Parses zero-knowledge JSON wake-up payloads delivered over UnifiedPush or a self-hosted relay.
 */
object PushWakeupParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses [raw] JSON into a [PushWakeupPayload], or returns `null` if malformed or missing
     * a non-blank `account_id`.
     */
    fun parse(raw: String): PushWakeupPayload? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
        return runCatching {
            val payload = json.decodeFromString<PushWakeupPayload>(trimmed)
            if (payload.accountId.isBlank()) {
                null
            } else {
                payload.copy(
                    accountId = payload.accountId.trim(),
                    mailbox = payload.mailbox.trim().ifEmpty { "INBOX" },
                )
            }
        }.getOrNull()
    }

    /**
     * Decodes UTF-8 [bytes] and parses them via [parse].
     */
    fun parse(bytes: ByteArray?): PushWakeupPayload? {
        if (bytes == null || bytes.isEmpty()) return null
        return parse(String(bytes, Charsets.UTF_8))
    }
}
