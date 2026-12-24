package top.xihale.puremail.push

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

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
 * Per-device AES-256-GCM encrypted wake-up envelope sent by `puremail-pushd` v1.
 */
@Serializable
data class EncryptedWakeupEnvelope(
    val v: Int = 0,
    val n: String = "",
    val ct: String = "",
)

/**
 * Parses zero-knowledge JSON wake-up payloads (both plaintext legacy and v1 per-device
 * AES-256-GCM encrypted envelopes) delivered over UnifiedPush or a self-hosted relay.
 */
object PushWakeupParser {
    const val WAKEUP_AAD = "puremail-wakeup-v1"
    private const val GCM_TAG_BITS = 128

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    /**
     * Parses [raw] JSON into a [PushWakeupPayload].
     *
     * When [wakeupKeyHex] is non-blank, only valid v1 AES-256-GCM encrypted envelopes are
     * accepted (failing closed on plaintext or unauthenticated payloads). Plaintext payloads
     * are only parsed when [wakeupKeyHex] is null or blank.
     */
    fun parse(
        raw: String,
        wakeupKeyHex: String? = null,
    ): PushWakeupPayload? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
        val requireEncrypted = !wakeupKeyHex.isNullOrBlank()
        val envelope =
            runCatching {
                json.decodeFromString<EncryptedWakeupEnvelope>(trimmed)
            }.getOrNull()
        val isV1Envelope =
            envelope != null &&
                envelope.v == 1 &&
                envelope.n.isNotBlank() &&
                envelope.ct.isNotBlank()
        if (isV1Envelope) {
            val decrypted = decryptEnvelope(envelope, wakeupKeyHex) ?: return null
            return parsePlaintext(decrypted)
        }
        if (requireEncrypted) return null
        return parsePlaintext(trimmed)
    }

    /**
     * Decodes UTF-8 [bytes] and parses them via [parse].
     */
    fun parse(
        bytes: ByteArray?,
        wakeupKeyHex: String? = null,
    ): PushWakeupPayload? {
        if (bytes == null || bytes.isEmpty()) return null
        return parse(String(bytes, Charsets.UTF_8), wakeupKeyHex)
    }

    private fun parsePlaintext(trimmed: String): PushWakeupPayload? {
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

    private fun decryptEnvelope(
        envelope: EncryptedWakeupEnvelope,
        keyHex: String?,
    ): String? {
        val keyBytes = decodeKeyHex(keyHex) ?: return null
        return runCatching {
            val decoder = Base64.getUrlDecoder()
            val nonce = decoder.decode(envelope.n)
            val ciphertext = decoder.decode(envelope.ct)
            if (nonce.size != 12 || ciphertext.size < 16) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKey = SecretKeySpec(keyBytes, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(WAKEUP_AAD.toByteArray(Charsets.UTF_8))
            val plaintext = cipher.doFinal(ciphertext)
            String(plaintext, Charsets.UTF_8)
        }.getOrNull()
    }

    internal fun decodeKeyHex(keyHex: String?): ByteArray? {
        if (keyHex.isNullOrBlank() || keyHex.length != 64) return null
        return runCatching {
            val out = ByteArray(32)
            for (i in 0 until 32) {
                val hi = Character.digit(keyHex[i * 2], 16)
                val lo = Character.digit(keyHex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            out
        }.getOrNull()
    }
}
