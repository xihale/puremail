package top.xihale.puremail.push

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore

class PushRelayClientTest {

    @Test
    fun `validateServerUrl accepts HTTPS and local dev HTTP hosts`() {
        assertEquals(
            "https://push.example.com",
            PushRelayClient.validateServerUrl("https://push.example.com/"),
        )
        assertEquals(
            "https://push.example.com:8443/relay",
            PushRelayClient.validateServerUrl("  https://push.example.com:8443/relay/// "),
        )
        assertEquals(
            "http://localhost:8080",
            PushRelayClient.validateServerUrl("http://localhost:8080/"),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            PushRelayClient.validateServerUrl("http://127.0.0.1:8080"),
        )
        assertEquals(
            "http://10.0.2.2:8080",
            PushRelayClient.validateServerUrl("http://10.0.2.2:8080"),
        )
    }

    @Test
    fun `validateServerUrl rejects insecure remote HTTP and malformed URLs`() {
        assertNull(PushRelayClient.validateServerUrl(""))
        assertNull(PushRelayClient.validateServerUrl("   "))
        assertNull(PushRelayClient.validateServerUrl("http://push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("ftp://push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("push.example.com"))
        assertNull(PushRelayClient.validateServerUrl("https://push.example.com?token=leak"))
        assertNull(PushRelayClient.validateServerUrl("https://push.example.com/foo bar"))
    }

    @Test
    fun `testConnection, syncAccounts, and clearAccounts return INVALID_URL for bad URL`() = runTest {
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
    fun `buildAccountPayloads includes only password accounts with stored secrets`() {
        val pwdAcc = Account(
            id = "acc-1",
            email = "me@qq.com",
            displayName = "QQ",
            username = "me@qq.com",
            imap = ServerEndpoint("imap.qq.com", 993, Security.TLS),
            smtp = ServerEndpoint("smtp.qq.com", 465, Security.TLS),
            color = 0xFF109BE6L,
            authentication = Authentication.PASSWORD,
        )
        val oauthAcc = pwdAcc.copy(
            id = "acc-2",
            email = "me@gmail.com",
            authentication = Authentication.GOOGLE,
        )
        val missingSecretAcc = pwdAcc.copy(id = "acc-3", email = "nosecret@example.com")
        val secrets = InMemorySecretStore(mapOf("acc-1" to "app-pass-123", "acc-2" to "oauth-tok"))

        val payloads = PushRelayClient.buildAccountPayloads(
            listOf(pwdAcc, oauthAcc, missingSecretAcc),
            secrets,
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
        val payload = PushRelayAccountPayload(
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
}
