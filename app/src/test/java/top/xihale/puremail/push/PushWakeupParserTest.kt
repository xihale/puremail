package top.xihale.puremail.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PushWakeupParserTest {
    @Test
    fun `parses valid zero-knowledge wakeup payload`() {
        val raw = """{"account_id":"acc-42","mailbox":"INBOX","uid":12345,"ts":1765900000}"""
        val parsed = PushWakeupParser.parse(raw)

        assertNotNull(parsed)
        assertEquals("acc-42", parsed?.accountId)
        assertEquals("INBOX", parsed?.mailbox)
        assertEquals(12345L, parsed?.uid)
        assertEquals(1765900000L, parsed?.ts)
    }

    @Test
    fun `defaults mailbox to INBOX and ignores unknown fields`() {
        val raw = """{"account_id":"acc-1","extra_field":"ignored"}"""
        val parsed = PushWakeupParser.parse(raw.toByteArray(Charsets.UTF_8))

        assertNotNull(parsed)
        assertEquals("acc-1", parsed?.accountId)
        assertEquals("INBOX", parsed?.mailbox)
        assertNull(parsed?.uid)
        assertNull(parsed?.ts)
    }

    @Test
    fun `rejects empty, malformed, or missing account_id payloads`() {
        assertNull(PushWakeupParser.parse(""))
        assertNull(PushWakeupParser.parse("not json"))
        assertNull(PushWakeupParser.parse("{}"))
        assertNull(PushWakeupParser.parse("""{"account_id":"   ","mailbox":"INBOX"}"""))
        assertNull(PushWakeupParser.parse(null as ByteArray?))
        assertNull(PushWakeupParser.parse(ByteArray(0)))
    }

    @Test
    fun `decrypts valid v1 AES-GCM encrypted wakeup envelope and rejects wrong key`() {
        val keyHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val wrongKeyHex = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val keyBytes = PushWakeupParser.decodeKeyHex(keyHex)!!
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val plaintext = """{"account_id":"acc-99","mailbox":"INBOX","uid":8079,"ts":1765900001}"""

        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, nonce),
        )
        cipher.updateAAD(PushWakeupParser.WAKEUP_AAD.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

        val encoder =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
        val envelopeJson =
            """{"v":1,"n":"${encoder.encodeToString(nonce)}","ct":"${encoder.encodeToString(ciphertext)}"}"""

        val parsed = PushWakeupParser.parse(envelopeJson, keyHex)
        assertNotNull(parsed)
        assertEquals("acc-99", parsed?.accountId)
        assertEquals("INBOX", parsed?.mailbox)
        assertEquals(8079L, parsed?.uid)
        assertEquals(1765900001L, parsed?.ts)

        // Wrong key or missing key must fail closed
        assertNull(PushWakeupParser.parse(envelopeJson, wrongKeyHex))
        assertNull(PushWakeupParser.parse(envelopeJson, null))
    }

    @Test
    fun `rejects plaintext wakeup payloads when wakeup key is configured`() {
        val keyHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val malformedKeyHex = "not-a-valid-64-char-hex-key"
        val plaintextJson = """{"account_id":"acc-42","mailbox":"INBOX","uid":12345,"ts":1765900000}"""
        val plaintextBytes = plaintextJson.toByteArray(Charsets.UTF_8)
        val partialEnvelopeWithPlaintext =
            """{"v":1,"n":"","ct":"","account_id":"acc-42","mailbox":"INBOX"}"""
        val wrongVersionWithPlaintext =
            """{"v":2,"n":"AAAA","ct":"BBBB","account_id":"acc-42","mailbox":"INBOX"}"""

        // Configured key must fail closed on plaintext String and ByteArray payloads
        assertNull(PushWakeupParser.parse(plaintextJson, keyHex))
        assertNull(PushWakeupParser.parse(plaintextBytes, keyHex))
        assertNull(PushWakeupParser.parse(partialEnvelopeWithPlaintext, keyHex))
        assertNull(PushWakeupParser.parse(wrongVersionWithPlaintext, keyHex))

        // Non-blank malformed key must also fail closed rather than falling back to plaintext
        assertNull(PushWakeupParser.parse(plaintextJson, malformedKeyHex))
        assertNull(PushWakeupParser.parse(plaintextBytes, malformedKeyHex))

        // Legacy unencrypted relays (null or blank key) continue to parse plaintext payloads
        val legacyNullKey = PushWakeupParser.parse(plaintextJson, null)
        assertNotNull(legacyNullKey)
        assertEquals("acc-42", legacyNullKey?.accountId)
        assertEquals("INBOX", legacyNullKey?.mailbox)
        assertEquals(12345L, legacyNullKey?.uid)
        assertEquals(1765900000L, legacyNullKey?.ts)

        val legacyBlankKey = PushWakeupParser.parse(plaintextBytes, "   ")
        assertNotNull(legacyBlankKey)
        assertEquals("acc-42", legacyBlankKey?.accountId)
    }
}
