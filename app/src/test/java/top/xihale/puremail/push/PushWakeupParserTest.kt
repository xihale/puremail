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
}
