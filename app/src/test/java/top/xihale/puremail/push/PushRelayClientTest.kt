package top.xihale.puremail.push

import android.annotation.SuppressLint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.AndroidKeystoreSecretStore
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.UserSettings
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLHandshakeException

class PushRelayClientTest {
    @Test
    fun `validateServerUrl accepts HTTPS and allows local dev HTTP only when debug flag is enabled`() {
        assertEquals(
            "https://push.example.com",
            PushRelayClient.validateServerUrl("https://push.example.com/", allowLocalHttp = false),
        )
        assertEquals(
            "https://push.example.com:8443/relay",
            PushRelayClient.validateServerUrl("  https://push.example.com:8443/relay/// ", allowLocalHttp = false),
        )
        assertEquals(
            "http://localhost:8080",
            PushRelayClient.validateServerUrl("http://localhost:8080/", allowLocalHttp = true),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            PushRelayClient.validateServerUrl("http://127.0.0.1:8080", allowLocalHttp = true),
        )
        assertEquals(
            "http://10.0.2.2:8080",
            PushRelayClient.validateServerUrl("http://10.0.2.2:8080", allowLocalHttp = true),
        )
    }

    @Test
    fun `validateServerUrl rejects cleartext local HTTP in release builds`() {
        assertNull(PushRelayClient.validateServerUrl("http://localhost:8080", allowLocalHttp = false))
        assertNull(PushRelayClient.validateServerUrl("http://127.0.0.1:8080", allowLocalHttp = false))
        assertNull(PushRelayClient.validateServerUrl("http://10.0.2.2:8080", allowLocalHttp = false))
        assertNull(PushRelayClient.validateServerUrl("http://[::1]:8080", allowLocalHttp = false))
    }

    @SuppressLint("AuthLeak")
    @Test
    fun `validateServerUrl rejects insecure remote HTTP, userinfo, and malformed URLs`() {
        assertNull(PushRelayClient.validateServerUrl(""))
        assertNull(PushRelayClient.validateServerUrl("   "))
        assertNull(PushRelayClient.validateServerUrl("http://push.example.com", allowLocalHttp = true))
        assertNull(PushRelayClient.validateServerUrl("ftp://push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("https://user:pass@push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("https://push.example.com?token=leak"))
        assertNull(PushRelayClient.validateServerUrl("https://push.example.com/foo bar"))
    }

    @Test
    fun `testConnection, syncAccounts, clearAccounts, and cleanupOldServer return INVALID_URL for bad URL`() =
        runTest {
            val client = PushRelayClient()

            val r1 = client.testConnection("http://insecure.example.com", "tok")
            assertTrue(r1 is PushRelayResult.Failure)
            assertEquals(PushRelayResult.FailureReason.INVALID_URL, (r1 as PushRelayResult.Failure).reason)

            val r2 = client.syncAccounts("http://insecure.example.com", "tok", emptyList())
            assertTrue(r2 is PushRelayResult.Failure)
            assertEquals(PushRelayResult.FailureReason.INVALID_URL, (r2 as PushRelayResult.Failure).reason)

            val r3 = client.clearAccounts("http://insecure.example.com", "tok")
            assertTrue(r3 is PushRelayResult.Failure)
            assertEquals(PushRelayResult.FailureReason.INVALID_URL, (r3 as PushRelayResult.Failure).reason)

            val cleanup =
                client.cleanupOldServer(
                    oldServerUrl = "http://insecure.example.com",
                    oldToken = "tok",
                    unifiedPushEndpoint = "https://ntfy.sh/up_test",
                )
            assertFalse(cleanup.isSuccess)
            assertFalse(cleanup.accountsCleared)
            assertFalse(cleanup.deviceUnregistered)
            assertEquals(PushRelayResult.FailureReason.INVALID_URL, cleanup.failure?.reason)
        }

    @Test
    fun `readBoundedUtf8 caps oversized responses at maxBytes`() {
        val oversized = ByteArray(PushRelayClient.MAX_RESPONSE_BYTES + 16_384) { 'A'.code.toByte() }
        val result = PushRelayClient.readBoundedUtf8(ByteArrayInputStream(oversized))

        assertEquals(PushRelayClient.MAX_RESPONSE_BYTES, result.length)
        assertTrue(result.all { it == 'A' })
    }

    @Test
    fun `parseHealthInfo parses multi-user healthz JSON`() {
        val raw = """{"status":"ok","service":"puremail-pushd","user":"xihale","registered_devices":2,"active_watchers":3}"""
        val info = PushRelayClient.parseHealthInfo(raw)

        assertNotNull(info)
        assertEquals("ok", info?.status)
        assertEquals("xihale", info?.user)
        assertEquals(2, info?.registeredDevices)
        assertEquals(3, info?.activeWatchers)
        assertNull(PushRelayClient.parseHealthInfo("not json"))
    }

    @Test
    fun `buildAccountPayloads defaults to empty when no accounts are opted in and filters strictly by opt-in`() {
        val pwdAcc1 =
            Account(
                id = "acc-1",
                email = "me@qq.com",
                displayName = "QQ",
                username = "me@qq.com",
                imap = ServerEndpoint("imap.qq.com", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.qq.com", 465, Security.TLS),
                color = 0xFF109BE6L,
                authentication = Authentication.PASSWORD,
            )
        val pwdAcc2 = pwdAcc1.copy(id = "acc-4", email = "notopted@example.com")
        val oauthAcc =
            pwdAcc1.copy(
                id = "acc-2",
                email = "me@gmail.com",
                authentication = Authentication.GOOGLE,
            )
        val missingSecretAcc = pwdAcc1.copy(id = "acc-3", email = "nosecret@example.com")
        val secrets =
            InMemorySecretStore(
                mapOf(
                    "acc-1" to "app-pass-123",
                    "acc-2" to "oauth-tok",
                    "acc-4" to "other-pass-456",
                ),
            )
        val allAccounts = listOf(pwdAcc1, pwdAcc2, oauthAcc, missingSecretAcc)

        // Default UserSettings has empty pushRelayAccountIds -> nothing uploaded.
        assertTrue(UserSettings().pushRelayAccountIds.isEmpty())
        assertTrue(PushRelayClient.buildAccountPayloads(allAccounts, secrets, emptySet()).isEmpty())

        // Opting in acc-1, acc-2 (OAuth), and acc-3 (missing secret) only produces acc-1.
        val payloads =
            PushRelayClient.buildAccountPayloads(
                accounts = allAccounts,
                secretStore = secrets,
                optedInAccountIds = setOf("acc-1", "acc-2", "acc-3"),
            )

        assertEquals(1, payloads.size)
        assertEquals("acc-1", payloads[0].id)
        assertEquals("imap.qq.com", payloads[0].imapHost)
        assertEquals(993, payloads[0].imapPort)
        assertEquals("tls", payloads[0].imapTls)
        assertEquals("app-pass-123", payloads[0].password)
    }

    @Test
    fun `PushRelayAccountPayload toString redacts password`() {
        val payload =
            PushRelayAccountPayload(
                id = "acc-1",
                email = "me@example.com",
                imapHost = "imap.example.com",
                imapPort = 993,
                imapTls = "tls",
                username = "me@example.com",
                password = "super-secret-password-999",
            )

        val rendered = payload.toString()
        assertFalse(rendered.contains("super-secret-password-999"))
        assertTrue(rendered.contains("password=[REDACTED]"))
        assertTrue(rendered.contains("imap.example.com"))
    }

    @Test
    fun `SecretStore enforces strict AES-GCM AAD binding and rejects legacy v1 ciphertexts`() {
        val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        val encode: (ByteArray) -> String = { Base64.getEncoder().encodeToString(it) }
        val decode: (String) -> ByteArray = { Base64.getDecoder().decode(it) }
        val aadAcc1 = AndroidKeystoreSecretStore.buildAad("puremail_master_key", "acc-1")
        val aadAcc2 = AndroidKeystoreSecretStore.buildAad("puremail_master_key", "acc-2")

        // Strict AAD-bound encryption
        val encoded =
            AndroidKeystoreSecretStore.encryptEntry(
                plaintext = "secret-for-acc-1",
                secretKey = key,
                aad = aadAcc1,
                base64Encode = encode,
            )
        assertTrue(encoded.startsWith(AndroidKeystoreSecretStore.AAD_PREFIX))
        assertEquals(
            "secret-for-acc-1",
            AndroidKeystoreSecretStore.decryptEntry(encoded, key, aadAcc1, decode),
        )

        // Swapping ciphertext to another key's AAD must fail authentication
        var threwAead = false
        try {
            AndroidKeystoreSecretStore.decryptEntry(encoded, key, aadAcc2, decode)
        } catch (_: AEADBadTagException) {
            threwAead = true
        }
        assertTrue("Expected AEADBadTagException when AAD mismatches", threwAead)

        // Legacy v1 ciphertext (no prefix, no AAD) is rejected by strict decryptEntry
        // but can be read via decryptLegacyEntry for one-time v1 -> v2 migration
        val legacyCipher = Cipher.getInstance("AES/GCM/NoPadding")
        legacyCipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = legacyCipher.iv
        val ct = legacyCipher.doFinal("legacy-secret".toByteArray(Charsets.UTF_8))
        val legacyPayload =
            ByteArray(iv.size + ct.size).apply {
                System.arraycopy(iv, 0, this, 0, iv.size)
                System.arraycopy(ct, 0, this, iv.size, ct.size)
            }
        val legacyEncoded = encode(legacyPayload)
        assertNull(AndroidKeystoreSecretStore.decryptEntry(legacyEncoded, key, aadAcc1, decode))
        val migratedPlaintext = AndroidKeystoreSecretStore.decryptLegacyEntry(legacyEncoded, key, decode)
        assertEquals("legacy-secret", migratedPlaintext)
        assertNull(AndroidKeystoreSecretStore.decryptLegacyEntry(encoded, key, decode))
        assertNull(AndroidKeystoreSecretStore.decryptLegacyEntry(encode(ByteArray(20)), key, decode))

        // Forging the AAD prefix onto a non-AAD ciphertext must also fail GCM tag authentication
        var threwForgedAead = false
        try {
            AndroidKeystoreSecretStore.decryptEntry(
                AndroidKeystoreSecretStore.AAD_PREFIX + legacyEncoded,
                key,
                aadAcc1,
                decode,
            )
        } catch (_: AEADBadTagException) {
            threwForgedAead = true
        }
        assertTrue("Expected AEADBadTagException for non-AAD ciphertext with forged prefix", threwForgedAead)

        // Truncated payload (< IV + GCM tag) must return null
        val truncated = AndroidKeystoreSecretStore.AAD_PREFIX + encode(ByteArray(20))
        assertNull(AndroidKeystoreSecretStore.decryptEntry(truncated, key, aadAcc1, decode))
    }

    @Test
    fun `SecretStore generates and persists random per-install UnifiedPush instance token`() {
        val store = InMemorySecretStore()
        assertNull(store.getUnifiedPushInstanceToken())

        val token1 = store.getOrCreateUnifiedPushInstanceToken()
        assertEquals(64, token1.length)
        assertNotEquals(UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN, token1)
        assertEquals(token1, store.getOrCreateUnifiedPushInstanceToken())

        // Even if legacy default token was somehow persisted, it is rejected and replaced
        store.put(top.xihale.puremail.data.SecretStore.UNIFIED_PUSH_INSTANCE_TOKEN_KEY, UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN)
        assertNull(store.getUnifiedPushInstanceToken())
        val rotated = store.getOrCreateUnifiedPushInstanceToken()
        assertNotEquals(UnifiedPushConnector.DEFAULT_INSTANCE_TOKEN, rotated)
    }

    @Test
    fun `classifyFailure distinguishes timeout, TLS, network, and unexpected exceptions`() {
        val timeout = PushRelayClient.classifyFailure(SocketTimeoutException("connect timed out"))
        assertEquals(PushRelayResult.FailureReason.TIMEOUT, timeout.reason)
        assertEquals("connect timed out", timeout.detail)

        val wrappedTimeout = PushRelayClient.classifyFailure(IOException("wrapper", SocketTimeoutException("read timed out")))
        assertEquals(PushRelayResult.FailureReason.TIMEOUT, wrappedTimeout.reason)

        val tls = PushRelayClient.classifyFailure(SSLHandshakeException("CertPathValidatorException"))
        assertEquals(PushRelayResult.FailureReason.TLS_ERROR, tls.reason)
        assertEquals("CertPathValidatorException", tls.detail)

        val network = PushRelayClient.classifyFailure(ConnectException("ECONNREFUSED"))
        assertEquals(PushRelayResult.FailureReason.NETWORK_ERROR, network.reason)
        assertEquals("ECONNREFUSED", network.detail)

        val unexpected = PushRelayClient.classifyFailure(IllegalStateException("unexpected state"))
        assertEquals(PushRelayResult.FailureReason.UNEXPECTED_ERROR, unexpected.reason)
        assertEquals("unexpected state", unexpected.detail)
    }
}
