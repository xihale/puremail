package top.xihale.puremail.push

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `testConnection returns INVALID_URL without making network calls for bad URL`() = runTest {
        val client = PushRelayClient()
        val res = client.testConnection("http://insecure.example.com", "tok")
        assertTrue(res is PushRelayResult.Failure)
        assertEquals(
            PushRelayResult.FailureReason.INVALID_URL,
            (res as PushRelayResult.Failure).reason,
        )
    }
}
